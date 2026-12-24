/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.commons.compress.harmony.unpack200;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.util.jar.JarOutputStream;

import org.apache.commons.compress.harmony.pack200.Pack200Adapter;
import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.apache.commons.compress.java.util.jar.Pack200.Unpacker;
import org.apache.commons.compress.utils.BoundedInputStream;

/**
 * This class provides the binding between the standard Pack200 interface and the internal interface for (un)packing. As
 * this uses generics for the SortedMap, this class must be compiled and run on a Java 1.5 system. However, Java 1.5 is
 * not necessary to use the internal libraries for unpacking.
 */
public class Pack200UnpackerAdapter extends Pack200Adapter implements Unpacker {

    /**
     * A {@link BoundedInputStream} that supports mark and reset when the stream it reads from does, restoring the
     * number of remaining bytes on reset, and that closes the stream it reads from.
     */
    private static final class MarkableBoundedInputStream extends BoundedInputStream {

        private final InputStream in;

        private long remaining;

        private long markedRemaining;

        MarkableBoundedInputStream(final InputStream in, final long size) {
            super(in, size);
            this.in = in;
            this.remaining = size;
            this.markedRemaining = size;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(in.available(), remaining);
        }

        @Override
        public void close() {
            try {
                in.close();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public long getBytesRemaining() {
            return remaining;
        }

        @Override
        public synchronized void mark(final int readlimit) {
            in.mark(readlimit);
            markedRemaining = remaining;
        }

        @Override
        public boolean markSupported() {
            return in.markSupported();
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            final int b = in.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(final byte[] b, final int off, final int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (remaining <= 0) {
                return -1;
            }
            final int bytesRead = in.read(b, off, (int) Math.min(len, remaining));
            if (bytesRead > 0) {
                remaining -= bytesRead;
            }
            return bytesRead;
        }

        @Override
        public synchronized void reset() throws IOException {
            in.reset();
            remaining = markedRemaining;
        }

        @Override
        public long skip(final long n) throws IOException {
            final long skipped = in.skip(Math.min(n, remaining));
            if (skipped > 0) {
                remaining -= skipped;
            }
            return skipped;
        }
    }

    /**
     * Creates a stream supporting mark and reset that reads from the given stream. When the number of bytes remaining
     * in the given stream is known, because it is a {@link BoundedInputStream} or a {@link FileInputStream} on a
     * regular file, the new stream is a {@link BoundedInputStream} bound by that number, so that the codecs reject
     * counts the input cannot satisfy instead of allocating memory for them.
     *
     * @param inputStream the stream to read from
     * @return a stream supporting mark and reset, bound when the length of {@code inputStream} is known
     */
    @SuppressWarnings("resource") // Caller closes.
    static InputStream newBoundedInputStream(final InputStream inputStream) {
        if (inputStream instanceof BoundedInputStream) {
            if (inputStream.markSupported()) {
                // Already bound.
                return inputStream;
            }
            return new MarkableBoundedInputStream(new BufferedInputStream(inputStream),
                ((BoundedInputStream) inputStream).getBytesRemaining());
        }
        if (inputStream instanceof FileInputStream) {
            final long remaining = remaining((FileInputStream) inputStream);
            if (remaining > 0) {
                return new MarkableBoundedInputStream(new BufferedInputStream(inputStream), remaining);
            }
        }
        // No limit
        return inputStream.markSupported() ? inputStream : new BufferedInputStream(inputStream);
    }

    /**
     * Gets the number of bytes remaining in the file the given stream reads from.
     *
     * @param fileInputStream the stream
     * @return the number of bytes remaining, or -1 if it cannot be determined
     */
    private static long remaining(final FileInputStream fileInputStream) {
        try {
            final FileChannel channel = fileInputStream.getChannel();
            return channel.size() - channel.position();
        } catch (final IOException e) {
            return -1;
        }
    }

    /*
     * (non-Javadoc)
     *
     * @see org.apache.commons.compress.java.util.jar.Pack200.Unpacker#unpack(java.io.InputStream,
     * java.util.jar.JarOutputStream)
     */
    @Override
    public void unpack(final InputStream in, final JarOutputStream out) throws IOException {
        if (in == null || out == null) {
            throw new IllegalArgumentException("Must specify both input and output streams");
        }
        completed(0);
        try {
            new Archive(in, out).unpack();
        } catch (final Pack200Exception e) {
            throw new IOException("Failed to unpack Jar:" + e);
        }
        completed(1);
    }

    /*
     * (non-Javadoc)
     *
     * @see org.apache.commons.compress.java.util.jar.Pack200.Unpacker#unpack(java.io.File,
     * java.util.jar.JarOutputStream)
     */
    @Override
    public void unpack(final File file, final JarOutputStream out) throws IOException {
        if (file == null || out == null) {
            throw new IllegalArgumentException("Must specify both input and output streams");
        }
        final int size = (int) file.length();
        final int bufferSize = size > 0 && size < DEFAULT_BUFFER_SIZE ? size : DEFAULT_BUFFER_SIZE;
        try (final InputStream in = new BufferedInputStream(Files.newInputStream(file.toPath()), bufferSize)) {
            unpack(in, out);
        }
    }
}
