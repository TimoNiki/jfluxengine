package jfe.hook;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collection;

public final class Hook {

    private static volatile OutputStream out;
    private static volatile boolean dead;
    private static volatile boolean blockNet;
    private static volatile int monPort = -1;
    private static final Object LOCK = new Object();
    private static volatile int inSend;

    private Hook() {}

    public static void init(Socket socket, int port, boolean block) {
        monPort = port;
        blockNet = block;
        try {
            out = new BufferedOutputStream(socket.getOutputStream(), 16384);
        } catch (Throwable t) {
            dead = true;
        }
    }

    public static void hello(long pid, String version, boolean block) {
        send("HELLO", "pid=" + pid + " java=" + version + (block ? " block-net" : ""));
    }

    public static void sys(String msg) {
        send("SYS", msg);
    }

    public static void fos(Object[] args) {
        if (args == null || args.length == 0 || args[0] == null) return;
        boolean append = args.length > 1 && Boolean.TRUE.equals(args[1]);
        send("FILEW", (append ? "append " : "write ") + args[0]);
    }

    public static void fis(Object[] args) {
        if (args == null || args.length == 0 || args[0] == null) return;
        send("FILER", "read " + args[0]);
    }

    public static void raf(Object[] args) {
        if (args == null || args.length < 2 || args[0] == null) return;
        String mode = String.valueOf(args[1]);
        boolean w = mode.indexOf('w') >= 0;
        send(w ? "FILEW" : "FILER", (w ? "rw " : "read ") + args[0] + " (" + mode + ")");
    }

    public static void fw(Object path, Object[] args) {
        if (path == null) return;
        boolean append = false;
        boolean sawRead = false;
        boolean sawWrite = false;
        if (args != null) {
            for (int i = 1; i < args.length; i++) {
                Object a = args[i];
                if (a instanceof OpenOption[]) {
                    for (OpenOption oo : (OpenOption[]) a) {
                        if (oo == StandardOpenOption.APPEND) append = true;
                        else if (oo == StandardOpenOption.READ) sawRead = true;
                        else if (oo == StandardOpenOption.WRITE) sawWrite = true;
                    }
                } else if (a instanceof Collection) {
                    for (Object oo : (Collection<?>) a) {
                        if (oo == StandardOpenOption.APPEND) append = true;
                        else if (oo == StandardOpenOption.READ) sawRead = true;
                        else if (oo == StandardOpenOption.WRITE) sawWrite = true;
                    }
                }
            }
        }
        if (append || sawWrite || !sawRead) {
            send("FILEW", (append ? "append " : "write ") + path);
        } else {
            send("FILER", "read " + path);
        }
    }

    public static void fch(Object path, Object[] args) {
        if (path == null) return;
        boolean append = false;
        boolean sawRead = false;
        boolean sawWrite = false;
        boolean hasAny = false;
        if (args != null) {
            for (int i = 1; i < args.length; i++) {
                Object a = args[i];
                if (a instanceof OpenOption[]) {
                    hasAny = true;
                    for (OpenOption oo : (OpenOption[]) a) {
                        if (oo == StandardOpenOption.APPEND) append = true;
                        else if (oo == StandardOpenOption.READ) sawRead = true;
                        else if (oo == StandardOpenOption.WRITE) sawWrite = true;
                    }
                } else if (a instanceof Collection) {
                    for (Object oo : (Collection<?>) a) {
                        if (oo instanceof OpenOption) {
                            hasAny = true;
                            if (oo == StandardOpenOption.APPEND) append = true;
                            else if (oo == StandardOpenOption.READ) sawRead = true;
                            else if (oo == StandardOpenOption.WRITE) sawWrite = true;
                        }
                    }
                }
            }
        }

        if (append || sawWrite) {
            send("FILEW", (append ? "append " : "write ") + path);
        } else {
            send("FILER", "read " + path);
        }
    }

    public static void fopenR(Object f) {
        if (f == null) return;
        send("FILER", "read " + f);
    }

    public static void fcreate(Object f) {
        if (f == null) return;
        send("FILEC", "create " + f);
    }

    public static void fdelete(Object f) {
        if (f == null) return;
        send("FILED", "delete " + f);
    }

    public static void fdeleteOnExit(Object f) {
        if (f == null) return;
        send("FILED", "delete-on-exit " + f);
    }

    public static void mkdir(Object f) {
        if (f == null) return;
        send("DIR", "mkdir " + f);
    }

    public static void fmove(Object src, Object dst) {
        send("MOVE", src + " -> " + dst);
    }

    public static void fcopy(Object src, Object dst) {
        send("COPY", src + " -> " + dst);
    }

    public static void fcopyA(Object[] args) {
        if (args == null || args.length < 2) return;
        send("COPY", "(stream) -> " + args[1]);
    }

    public static void fattr(Object f) {
        if (f == null) return;
        send("FILEM", "chmod " + f);
    }

    public static void ftempA(Object[] args) {
        if (args == null || args.length == 0) return;
        Object dir = null;
        Object prefix;
        Object suffix;
        if (args.length >= 3 && args[0] instanceof Path) {
            dir = args[0];
            prefix = args[1];
            suffix = args[2];
        } else {
            prefix = args[0];
            suffix = args.length > 1 ? args[1] : null;
        }
        send("TEMP", "temp-file dir=" + (dir == null ? "<tmp>" : dir) + " prefix=" + prefix + " suffix=" + suffix);
    }

    public static void ftempdirA(Object[] args) {
        if (args == null || args.length == 0) return;
        Object dir = null;
        Object prefix;
        if (args[0] instanceof Path) {
            dir = args[0];
            prefix = args.length > 1 ? args[1] : null;
        } else {
            prefix = args[0];
        }
        send("TEMP", "temp-dir dir=" + (dir == null ? "<tmp>" : dir) + " prefix=" + prefix);
    }

    private static boolean isMonitor(InetSocketAddress isa) {
        if (monPort < 0 || isa == null) return false;
        if (isa.getPort() != monPort) return false;
        InetAddress a = isa.getAddress();
        return a != null && a.isLoopbackAddress();
    }

    public static void tcp(Object sa) throws IOException {
        String s;
        if (sa instanceof InetSocketAddress) {
            InetSocketAddress isa = (InetSocketAddress) sa;
            if (isMonitor(isa)) return;
            s = "connect " + isa.getHostString() + ":" + isa.getPort();
        } else {
            s = "connect " + sa;
        }
        if (blockNet) {
            send("BLK", "TCP " + s);
            throw new IOException("jfluxengine: network blocked (--block-net)");
        }
        send("TCP", s);
    }

    public static void udp(Object pkt) throws IOException {
        try {
            if (pkt instanceof DatagramPacket) {
                DatagramPacket p = (DatagramPacket) pkt;
                SocketAddress sa = p.getSocketAddress();
                if (sa instanceof InetSocketAddress && isMonitor((InetSocketAddress) sa)) return;
                if (blockNet) {
                    send("BLK", "UDP send " + sa);
                    throw new IOException("jfluxengine: network blocked (--block-net)");
                }
                send("UDP", "send " + sa);
                return;
            }
        } catch (IOException e) {
            throw e;
        } catch (Throwable ignore) {
        }
        send("UDP", "send " + pkt);
    }

    public static void url(Object u) throws IOException {
        try {
            URL url = (URL) u;
            String proto = url.getProtocol() == null ? "" : url.getProtocol().toLowerCase();
            if (!proto.equals("http") && !proto.equals("https") && !proto.equals("ftp")
                    && !proto.equals("ws") && !proto.equals("wss")) {
                return;
            }
            if (blockNet) {
                send("BLK", "URL " + url);
                throw new IOException("jfluxengine: network blocked (--block-net)");
            }
            send("URL", url.toString());
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            send("URL", String.valueOf(u));
        }
    }

    private static volatile java.lang.reflect.Method mHttpMethod;
    private static volatile java.lang.reflect.Method mHttpUri;

    public static void http(Object req) throws IOException {
        try {
            java.lang.reflect.Method mm = mHttpMethod;
            java.lang.reflect.Method mu = mHttpUri;
            if (mm == null || mu == null) {
                synchronized (LOCK) {
                    if (mHttpMethod == null) mHttpMethod = httpApiMethod(req.getClass(), "method");
                    if (mHttpUri == null) mHttpUri = httpApiMethod(req.getClass(), "uri");
                    mm = mHttpMethod;
                    mu = mHttpUri;
                }
            }
            String method = (String) mm.invoke(req);
            String uri = String.valueOf(mu.invoke(req));
            if (blockNet) {
                send("BLK", "HTTP " + method + " " + uri);
                throw new IOException("jfluxengine: network blocked (--block-net)");
            }
            send("HTTP", method + " " + uri);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            send("HTTP", String.valueOf(req));
        }
    }

    private static java.lang.reflect.Method httpApiMethod(Class<?> impl, String name) throws Exception {
        java.util.Deque<Class<?>> q = new java.util.ArrayDeque<>();
        q.push(impl);
        while (!q.isEmpty()) {
            Class<?> c = q.pop();
            if (c.getName().equals("java.net.http.HttpRequest")) {
                return c.getMethod(name);
            }
            Class<?> sup = c.getSuperclass();
            if (sup != null) q.push(sup);
            for (Class<?> i : c.getInterfaces()) q.push(i);
        }
        throw new NoSuchMethodException("java.net.http.HttpRequest." + name);
    }

    public static void dnsq(String host) throws UnknownHostException {
        if (host == null) return;

        if (host.indexOf(':') >= 0 || host.matches("[0-9.]+")) return;
        if (blockNet) {
            send("BLK", "DNS " + host);
            throw new UnknownHostException("jfluxengine: network blocked (--block-net)");
        }
        send("DNSQ", "? " + host);
    }

    public static void dnsr(String host, Object addrs) {
        try {
            if (addrs instanceof InetAddress[]) {
                InetAddress[] aa = (InetAddress[]) addrs;
                StringBuilder sb = new StringBuilder(host).append(" ->");
                for (InetAddress a : aa) {
                    sb.append(' ').append(a.getHostAddress());
                }
                send("DNSR", sb.toString());
            } else if (addrs instanceof InetAddress) {
                send("DNSR", host + " -> " + ((InetAddress) addrs).getHostAddress());
            }
        } catch (Throwable ignore) {
        }
    }

    public static void proc(Object o) {
        try {
            ProcessBuilder pb = (ProcessBuilder) o;
            StringBuilder sb = new StringBuilder("exec ");
            boolean first = true;
            for (String part : pb.command()) {
                if (!first) sb.append(' ');
                first = false;
                if (part.indexOf(' ') >= 0) {
                    sb.append('"').append(part).append('"');
                } else {
                    sb.append(part);
                }
            }
            File d = pb.directory();
            if (d != null) sb.append(" (dir ").append(d).append(')');
            send("EXEC", sb.toString());
        } catch (Throwable t) {
            send("EXEC", String.valueOf(o));
        }
    }

    private static void send(String tag, String detail) {
        OutputStream o = out;
        if (o == null || dead || inSend > 0) return;
        StringBuilder sb = new StringBuilder(tag.length() + (detail == null ? 0 : detail.length()) + 2);
        sb.append(tag).append('\t');
        if (detail != null) {
            for (int i = 0; i < detail.length(); i++) {
                char c = detail.charAt(i);
                if (c == '\t' || c == '\n' || c == '\r') c = ' ';
                sb.append(c);
            }
        }
        final byte[] b = sb.toString().getBytes(StandardCharsets.UTF_8);
        synchronized (LOCK) {
            if (dead || inSend > 0) return;
            inSend++;
            try {
                o.write(b);
                o.write('\n');
                o.flush();
            } catch (Throwable t) {
                dead = true;
            } finally {
                inSend--;
            }
        }
    }
}
