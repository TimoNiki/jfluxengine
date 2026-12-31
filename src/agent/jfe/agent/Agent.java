package jfe.agent;

import java.io.ByteArrayInputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import javassist.ClassClassPath;
import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtConstructor;
import javassist.CtMethod;

public final class Agent {

    private static volatile boolean initialized = false;
    private static ClassPool pool;
    private static final Set<String> reported = new HashSet<>();

    private Agent() {}

    public static void premain(String args, Instrumentation inst) {
        if (initialized) return;
        initialized = true;
        try {
            setup(args, inst);
        } catch (Throwable t) {
            try {
                jfe.hook.Hook.sys("agent failed to initialize fully: " + t);
            } catch (Throwable ignore) {
            }
        }
    }

    private static void setup(String args, Instrumentation inst) throws Exception {
        String port = "0";
        boolean block = false;
        String dir = null;
        if (args != null && !args.isEmpty()) {
            for (String kv : args.split(",")) {
                int eq = kv.indexOf('=');
                if (eq <= 0) continue;
                String k = kv.substring(0, eq).trim();
                String v = kv.substring(eq + 1).trim();
                if (k.equals("port")) port = v;
                else if (k.equals("block")) block = v.equals("1");
                else if (k.equals("dir")) dir = v;
            }
        }
        if (dir == null || dir.isEmpty()) {
            try {
                dir = System.getenv("JFLUXENGINE_DIR");
            } catch (Throwable ignore) {
            }
        }

        Socket sock = new Socket("127.0.0.1", Integer.parseInt(port));
        jfe.hook.Hook.init(sock, Integer.parseInt(port), block);
        jfe.hook.Hook.hello(ProcessHandle.current().pid(),
                System.getProperty("java.version"), block);

        if (dir != null && !dir.isEmpty()) {
            try {
                Path pidFile = Paths.get(dir, "child.pid");
                if (!Files.exists(pidFile)) {
                    Files.write(pidFile,
                            String.valueOf(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignore) {
            }
        }

        pool = ClassPool.getDefault();
        pool.appendClassPath(new ClassClassPath(jfe.hook.Hook.class));
        pool.appendClassPath(new ClassClassPath(Agent.class));

        inst.addTransformer(new T(), true);
        Set<String> targets = T.TARGETS;
        int retransformed = 0;
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (targets.contains(c.getName())) {
                try {
                    inst.retransformClasses(c);
                    retransformed++;
                } catch (Throwable t) {
                    jfe.hook.Hook.sys("retransform failed for " + c.getName() + " - " + t);
                }
            }
        }
        jfe.hook.Hook.sys("jfluxengine agent active: hooks on " + targets.size()
                + " classes, " + retransformed + " retransformed" + (block ? ", network blocking enabled" : ""));
    }

    static final class T implements ClassFileTransformer {

        static final Set<String> TARGETS = new HashSet<>();
        static {
            Collections.addAll(TARGETS,
                    "java.io.FileOutputStream",
                    "java.io.FileInputStream",
                    "java.io.RandomAccessFile",
                    "java.io.File",
                    "java.nio.file.Files",
                    "java.nio.channels.FileChannel",
                    "java.nio.channels.AsynchronousFileChannel",
                    "java.net.Socket",
                    "sun.nio.ch.SocketChannelImpl",
                    "java.net.DatagramSocket",
                    "java.net.InetAddress",
                    "java.net.URL",
                    "jdk.internal.net.http.HttpClientImpl",
                    "java.lang.ProcessBuilder");
        }

        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> beingRedefined,
                                ProtectionDomain pd, byte[] buf) {
            if (className == null || buf == null) return null;
            String n = className.replace('/', '.');
            if (!TARGETS.contains(n)) return null;
            try {
                CtClass cc = pool.makeClass(new ByteArrayInputStream(buf));
                apply(n, cc);
                byte[] out = cc.toBytecode();
                cc.detach();
                return out;
            } catch (Throwable t) {
                if (reported.add(n)) {
                    jfe.hook.Hook.sys("hook not installed for " + n + ": " + t);
                }
                return null;
            }
        }

        private void apply(String n, CtClass cc) throws Exception {
            if (n.equals("java.io.FileOutputStream")) {
                for (CtConstructor c : cc.getDeclaredConstructors()) {
                    if (c.getMethodInfo().getDescriptor().contains("Ljava/io/FileDescriptor;")) continue;
                    c.insertBefore("{ jfe.hook.Hook.fos($args); }");
                }
            } else if (n.equals("java.io.FileInputStream")) {
                for (CtConstructor c : cc.getDeclaredConstructors()) {
                    if (c.getMethodInfo().getDescriptor().contains("Ljava/io/FileDescriptor;")) continue;
                    c.insertBefore("{ jfe.hook.Hook.fis($args); }");
                }
            } else if (n.equals("java.io.RandomAccessFile")) {
                for (CtConstructor c : cc.getDeclaredConstructors()) {
                    c.insertBefore("{ jfe.hook.Hook.raf($args); }");
                }
            } else if (n.equals("java.io.File")) {
                insert(cc, "mkdir", "{ jfe.hook.Hook.mkdir((Object)$0); }");
                insert(cc, "mkdirs", "{ jfe.hook.Hook.mkdir((Object)$0); }");
                insert(cc, "delete", "{ jfe.hook.Hook.fdelete((Object)$0); }");
                insert(cc, "deleteOnExit", "{ jfe.hook.Hook.fdeleteOnExit((Object)$0); }");
                insert(cc, "createNewFile", "{ jfe.hook.Hook.fcreate((Object)$0); }");
                insert(cc, "renameTo", "{ jfe.hook.Hook.fmove((Object)$0, (Object)$1); }");
                insert(cc, "setExecutable", "{ jfe.hook.Hook.fattr((Object)$0); }");
                insert(cc, "setWritable", "{ jfe.hook.Hook.fattr((Object)$0); }");
                insert(cc, "setReadable", "{ jfe.hook.Hook.fattr((Object)$0); }");
            } else if (n.equals("java.nio.file.Files")) {
                for (CtMethod m : cc.getDeclaredMethods()) {
                    String mn = m.getName();
                    String d = m.getMethodInfo().getDescriptor();
                    if (!d.startsWith("(Ljava/nio/file/Path;")) {
                        if (mn.equals("createTempFile") && d.startsWith("(Ljava/lang/String;")) {
                            m.insertBefore("{ jfe.hook.Hook.ftempA($args); }");
                        } else if (mn.equals("createTempDirectory") && d.startsWith("(Ljava/lang/String;")) {
                            m.insertBefore("{ jfe.hook.Hook.ftempdirA($args); }");
                        } else if (mn.equals("copy") && d.startsWith("(Ljava/io/InputStream;")) {
                            m.insertBefore("{ jfe.hook.Hook.fcopyA($args); }");
                        }
                        continue;
                    }
                    switch (mn) {
                        case "createDirectory":
                        case "createDirectories":
                        case "createFile":
                        case "createSymbolicLink":
                        case "createLink":
                            m.insertBefore("{ jfe.hook.Hook.fcreate((Object)$1); }");
                            break;
                        case "createTempFile":
                            m.insertBefore("{ jfe.hook.Hook.ftempA($args); }");
                            break;
                        case "createTempDirectory":
                            m.insertBefore("{ jfe.hook.Hook.ftempdirA($args); }");
                            break;
                        case "delete":
                        case "deleteIfExists":
                            m.insertBefore("{ jfe.hook.Hook.fdelete((Object)$1); }");
                            break;
                        case "move":
                            m.insertBefore("{ jfe.hook.Hook.fmove((Object)$1, (Object)$2); }");
                            break;
                        case "copy":
                            m.insertBefore("{ jfe.hook.Hook.fcopy((Object)$1, (Object)$2); }");
                            break;
                        case "write":
                        case "writeString":
                        case "newOutputStream":
                        case "newBufferedWriter":
                            m.insertBefore("{ jfe.hook.Hook.fw((Object)$1, $args); }");
                            break;
                        case "newByteChannel":
                            m.insertBefore("{ jfe.hook.Hook.fch((Object)$1, $args); }");
                            break;
                        case "newInputStream":
                        case "newBufferedReader":
                        case "readAllBytes":
                        case "readAllLines":
                        case "readString":
                            m.insertBefore("{ jfe.hook.Hook.fopenR((Object)$1); }");
                            break;
                        default:
                            break;
                    }
                }
            } else if (n.equals("java.nio.channels.FileChannel")
                    || n.equals("java.nio.channels.AsynchronousFileChannel")) {
                for (CtMethod m : cc.getDeclaredMethods()) {
                    if (m.getName().equals("open")
                            && m.getMethodInfo().getDescriptor().startsWith("(Ljava/nio/file/Path;")) {
                        m.insertBefore("{ jfe.hook.Hook.fch((Object)$1, $args); }");
                    }
                }
            } else if (n.equals("java.net.Socket")) {

                for (CtMethod m : cc.getDeclaredMethods("connect")) {
                    if (m.getMethodInfo().getDescriptor().equals("(Ljava/net/SocketAddress;I)V")) {
                        m.insertBefore("{ jfe.hook.Hook.tcp((Object)$1); }");
                    }
                }
            } else if (n.equals("sun.nio.ch.SocketChannelImpl")) {
                insert(cc, "connect", "{ jfe.hook.Hook.tcp((Object)$1); }");
            } else if (n.equals("java.net.DatagramSocket")) {
                insert(cc, "send", "{ jfe.hook.Hook.udp((Object)$1); }");
            } else if (n.equals("java.net.InetAddress")) {
                for (CtMethod m : cc.getDeclaredMethods()) {
                    String mn = m.getName();
                    if ((mn.equals("getByName") || mn.equals("getAllByName"))
                            && m.getMethodInfo().getDescriptor().startsWith("(Ljava/lang/String;")) {
                        m.insertBefore("{ jfe.hook.Hook.dnsq($1); }");
                        m.insertAfter("{ jfe.hook.Hook.dnsr($1, (Object)$_); }", false);
                    }
                }
            } else if (n.equals("java.net.URL")) {
                insert(cc, "openConnection", "{ jfe.hook.Hook.url((Object)$0); }");
            } else if (n.equals("jdk.internal.net.http.HttpClientImpl")) {

                for (CtMethod m : cc.getDeclaredMethods()) {
                    String mn = m.getName();
                    if ((mn.equals("send") || mn.equals("sendAsync"))
                            && java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                        m.insertBefore("{ jfe.hook.Hook.http((Object)$1); }");
                    }
                }
            } else if (n.equals("java.lang.ProcessBuilder")) {
                for (CtMethod m : cc.getDeclaredMethods("start")) {
                    if (java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                        m.insertBefore("{ jfe.hook.Hook.proc((Object)$0); }");
                    }
                }
            }
        }

        private static void insert(CtClass cc, String name, String snippet) throws Exception {
            for (CtMethod m : cc.getDeclaredMethods(name)) {
                m.insertBefore(snippet);
            }
        }
    }
}
