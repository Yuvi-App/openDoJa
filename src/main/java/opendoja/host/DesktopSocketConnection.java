package opendoja.host;

import com.docomostar.io.ConnectionException;
import com.docomostar.io.SocketConnection;
import javax.microedition.io.ConnectionNotFoundException;
import javax.microedition.io.Connector;
import java.io.*;
import java.net.*;

public final class DesktopSocketConnection implements SocketConnection, AutoCloseable {
    private enum State { INITIAL, PORT_OPEN, CONNECTING, CONNECTED, CLOSED }

    private final String host;
    private final int port;
    private final int mode;
    private final boolean timeouts;
    private final DoJaRuntime ownerRuntime;
    private volatile State state = State.INITIAL;
    private Socket socket;
    private String address;
    private String localAddress;
    private int localPort;

    public DesktopSocketConnection(String name, int mode, boolean timeouts) throws IOException {
        if (mode != Connector.READ && mode != Connector.WRITE && mode != Connector.READ_WRITE) {
            throw new IllegalArgumentException("Invalid connector mode: " + mode);
        }
        try {
            URI uri = new URI(name);
            if (!"socket".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())) {
                throw new URISyntaxException(name, "Expected socket://host:port");
            }
            host = uri.getHost();
            port = uri.getPort();
        } catch (URISyntaxException invalid) {
            var failure = new ConnectionNotFoundException("Unsupported socket URI: " + name);
            failure.initCause(invalid);
            throw failure;
        }
        this.mode = mode;
        this.timeouts = timeouts;
        ownerRuntime = DoJaRuntime.current();
        if (ownerRuntime != null) ownerRuntime.registerShutdownResource(this);
    }

    @Override
    public synchronized void openRemotePort() throws IOException {
        requireState(State.INITIAL);
        Socket opened = new Socket();
        try {
            opened.bind(new InetSocketAddress(0));
            if (timeouts) opened.setSoTimeout(10_000);
            socket = opened;
            localAddress = opened.getLocalAddress().getHostAddress();
            localPort = opened.getLocalPort();
            state = State.PORT_OPEN;
        } catch (IOException failure) {
            try { opened.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw translate(failure);
        }
    }

    @Override
    public void connect() throws IOException {
        Socket connecting;
        synchronized (this) {
            requireState(State.PORT_OPEN);
            state = State.CONNECTING;
            connecting = socket;
        }
        try {
            // Do not hold the monitor during a blocking connect: close() must cancel it.
            connecting.connect(new InetSocketAddress(host, port), timeouts ? 10_000 : 0);
            synchronized (this) {
                if (state == State.CLOSED) throw new SocketException("Connection closed");
                address = connecting.getInetAddress().getHostAddress();
                localAddress = connecting.getLocalAddress().getHostAddress();
                localPort = connecting.getLocalPort();
                state = State.CONNECTED;
            }
        } catch (IOException failure) {
            try { close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw translate(failure);
        }
    }

    @Override
    public void connect(String address, int port) throws IOException {
        throw new ConnectionException(ConnectionException.NO_USE, "STAR peer-to-peer TCP is not implemented");
    }

    @Override
    public void listen(String address, int port) throws IOException {
        throw new ConnectionException(ConnectionException.NO_USE, "STAR peer-to-peer TCP is not implemented");
    }

    @Override
    public synchronized InputStream openInputStream() throws IOException {
        requireState(State.CONNECTED);
        if (mode == Connector.WRITE) throw new ConnectionException(ConnectionException.NO_USE, "Connection is write-only");
        try {
            return new FilterInputStream(socket.getInputStream()) {
                private boolean streamClosed;
                private <T> T readSocket(IOOperation<T> operation) throws IOException {
                    return io(() -> {
                        if (streamClosed || state == State.CLOSED) throw new IOException("Stream closed");
                        return operation.run();
                    });
                }
                @Override public int read() throws IOException { return readSocket(in::read); }
                @Override public int read(byte[] b, int off, int len) throws IOException { return readSocket(() -> in.read(b, off, len)); }
                @Override public long skip(long n) throws IOException { return readSocket(() -> in.skip(n)); }
                @Override public int available() throws IOException { return readSocket(in::available); }
                @Override public void close() { streamClosed = true; }
            };
        } catch (IOException failure) { throw translate(failure); }
    }

    @Override
    public DataInputStream openDataInputStream() throws IOException {
        return new DataInputStream(openInputStream());
    }

    @Override
    public synchronized OutputStream openOutputStream() throws IOException {
        requireState(State.CONNECTED);
        if (mode == Connector.READ) throw new ConnectionException(ConnectionException.NO_USE, "Connection is read-only");
        try {
            return new FilterOutputStream(socket.getOutputStream()) {
                private boolean streamClosed;
                private <T> T writeSocket(IOOperation<T> operation) throws IOException {
                    return io(() -> {
                        if (streamClosed || state == State.CLOSED) throw new IOException("Stream closed");
                        return operation.run();
                    });
                }
                @Override public void write(int b) throws IOException { writeSocket(() -> { out.write(b); return null; }); }
                @Override public void write(byte[] b, int off, int len) throws IOException { writeSocket(() -> { out.write(b, off, len); return null; }); }
                @Override public void flush() throws IOException { writeSocket(() -> { out.flush(); return null; }); }
                @Override public void close() throws IOException {
                    if (streamClosed) return;
                    try { flush(); } finally { streamClosed = true; }
                }
            };
        } catch (IOException failure) { throw translate(failure); }
    }

    @Override
    public DataOutputStream openDataOutputStream() throws IOException {
        return new DataOutputStream(openOutputStream());
    }

    @Override
    public synchronized void close() throws IOException {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        try {
            if (socket != null) socket.close();
        } catch (IOException failure) {
            throw translate(failure);
        } finally {
            if (ownerRuntime != null) ownerRuntime.unregisterShutdownResource(this);
        }
    }

    @Override public synchronized String getAddress() { return address; }
    @Override public int getPort() { return port; }
    @Override public synchronized String getLocalAddress() { return localAddress; }
    @Override public synchronized int getLocalPort() { return localPort; }

    private void requireState(State expected) {
        if (state != expected) throw new IllegalStateException("Socket is " + state + "; expected " + expected);
    }

    @FunctionalInterface
    private interface IOOperation<T> { T run() throws IOException; }

    private <T> T io(IOOperation<T> operation) throws IOException {
        try { return operation.run(); } catch (IOException failure) { throw translate(failure); }
    }

    private static IOException translate(IOException failure) {
        if (failure instanceof ConnectionException) return failure;
        int status = ConnectionException.UNDEFINED;
        if (failure instanceof SocketTimeoutException) status = ConnectionException.TIMEOUT;
        else if (failure instanceof InterruptedIOException) status = ConnectionException.SYSTEM_ABORT;
        else if (failure instanceof UnknownHostException || failure instanceof ConnectException || failure instanceof NoRouteToHostException)
            status = ConnectionException.OUT_OF_SERVICE;
        var translated = new ConnectionException(status, failure.getMessage());
        translated.initCause(failure);
        return translated;
    }
}
