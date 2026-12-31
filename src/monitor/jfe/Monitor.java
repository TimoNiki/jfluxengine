package jfe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarFile;

public final class Monitor {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final int MAX_SUMMARY = 25;

    private static final Map<String, String> PREFIX = new HashMap<>();
    static {
        for (String t : new String[]{"FILEW", "FILER", "FILEC", "FILED", "MOVE", "COPY", "TEMP", "FILEM"}) {
            PREFIX.put(t, "[FILE ]");
        }
        PREFIX.put("DIR", "[DIR  ]");
        PREFIX.put("TCP", "[NET  ]");
        PREFIX.put("UDP", "[NET  ]");
        PREFIX.put("URL", "[NET  ]");
        PREFIX.put("HTTP", "[NET  ]");
        PREFIX.put("BLK", "[NET! ]");
        PREFIX.put("DNSQ", "[DNS  ]");
        PREFIX.put("DNSR", "[DNS  ]");
        PREFIX.put("EXEC", "[PROC ]");
        PREFIX.put("SYS", "[SYS  ]");
        PREFIX.put("OUT", "[jar  ]");
        PREFIX.put("ERR", "[jar! ]");
    }

    private static final Map<String, Long> counts = new ConcurrentHashMap<>();
    private static final Set<String> written = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> created = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> deleted = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> dirsMade = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> movedOrCopied = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> netTargets = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> dnsNames = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> execs = Collections.synchronizedSet(new LinkedHashSet<>());

    private static final Object EMIT_LOCK = new Object();
    private static String lastSig = "";
    private static String lastTs = "";
    private static int lastCount = 0;

    private static LogFile log;
    private static volatile Process child;
    private static volatile boolean running = true;
    private static final AtomicInteger jvmCount = new AtomicInteger();
    private static volatile boolean multiJvm;
    private static volatile boolean agentConnected;

    private Monitor() {}

    public static void main(String[] args) {
        int code = 0;
        try {
            code = run(args);
        } catch (Throwable t) {
            System.err.println("[jfluxengine] error: " + t);
            code = 1;
        }
        System.exit(code);
    }

    private static int run(String[] rawArgs) throws Exception {
        List<String> pos = new ArrayList<>();
        boolean blockNet = false;
        List<String> jvmArgs = new ArrayList<>();
        List<String> progArgs = new ArrayList<>();
        for (int i = 0; i < rawArgs.length; i++) {
            String a = rawArgs[i];
            if (a.equals("--help") || a.equals("-h")) {
                printUsage();
                return 0;
            } else if (a.equals("--block-net")) {
                blockNet = true;
            } else if (a.equals("--jvm-arg")) {
                if (++i >= rawArgs.length) {
                    System.err.println("[jfluxengine] --jvm-arg requires a value");
                    return 2;
                }
                jvmArgs.add(rawArgs[i]);
            } else if (a.equals("--program-arg")) {
                if (++i >= rawArgs.length) {
                    System.err.println("[jfluxengine] --program-arg requires a value");
                    return 2;
                }
                progArgs.add(rawArgs[i]);
            } else if (a.startsWith("--")) {
                System.err.println("[jfluxengine] unknown option: " + a);
                printUsage();
                return 2;
            } else {
                pos.add(a);
            }
        }
        if (pos.isEmpty()) {
            printUsage();
            return 2;
        }
        Path target = Paths.get(pos.get(0)).toAbsolutePath().normalize();
        if (!Files.isRegularFile(target)) {
            System.err.println("[jfluxengine] JAR file not found: " + target);
            return 2;
        }

        Path selfJar = Paths.get(Monitor.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path selfDir = selfJar.toAbsolutePath().getParent();
        Path agentJar = selfDir.resolve("jfluxengine-agent.jar");
        if (!Files.isRegularFile(agentJar)) {
            System.err.println("[jfluxengine] agent not found: " + agentJar);
            return 2;
        }

        String mainClass;
        try (JarFile jf = new JarFile(target.toFile())) {
            mainClass = (jf.getManifest() != null && jf.getManifest().getMainAttributes() != null)
                    ? jf.getManifest().getMainAttributes().getValue("Main-Class")
                    : null;
        }
        if (mainClass == null) {
            System.err.println("[jfluxengine] no Main-Class in manifest, not an executable JAR: " + target);
            return 2;
        }

        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String javaBin = Paths.get(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();

        Path dataDir = selfDir.resolve("jfluxengine-data");
        Path runDir = dataDir.resolve("run_" + LocalDateTime.now().format(STAMP_FMT));
        Files.createDirectories(runDir);
        Path pointer = dataDir.resolve("last_run");
        if (Files.exists(pointer)) {
            String prev = new String(Files.readAllBytes(pointer), StandardCharsets.UTF_8).trim();
            System.err.println("[jfluxengine] warning: a previous run exists (" + prev
                    + "); ./stop will stop the most recent one");
        }
        Files.write(pointer, runDir.getFileName().toString().getBytes(StandardCharsets.UTF_8));

        log = new LogFile(runDir);

        ServerSocket ss = new ServerSocket();
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 32);
        ss.setSoTimeout(500);
        int port = ss.getLocalPort();

        String agentOpts = "port=" + port + ",block=" + (blockNet ? "1" : "0");

        String safeAgent = copyAgentToSafePath(agentJar, windows);
        Path agentForLaunch = (safeAgent != null ? Paths.get(safeAgent) : agentJar.toAbsolutePath());
        final Path stagedAgent = (safeAgent != null ? Paths.get(safeAgent) : null);

        List<String> cmd = new ArrayList<>();
        cmd.add(javaBin);
        cmd.add("-javaagent:" + agentForLaunch + "=" + agentOpts);
        cmd.addAll(jvmArgs);
        cmd.add("-jar");
        cmd.add(target.toString());
        cmd.addAll(progArgs);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);

        if (safeAgent != null) {
            pb.environment().put("JAVA_TOOL_OPTIONS", "-javaagent:" + safeAgent + "=" + agentOpts);
        } else {
            System.err.println("[jfluxengine] warning: could not stage a space-free agent copy,"
                    + " JVMs launched by the jar itself will not be monitored");
        }
        pb.environment().put("JFLUXENGINE_DIR", runDir.toAbsolutePath().toString());
        pb.environment().put("JFLUXENGINE", "1");

        long t0 = System.nanoTime();
        child = pb.start();

        Files.write(runDir.resolve("monitor.pid"),
                String.valueOf(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8));
        Files.write(runDir.resolve("child.pid"),
                String.valueOf(child.pid()).getBytes(StandardCharsets.UTF_8));
        if (stagedAgent != null) {
            Files.write(runDir.resolve("staged-agent.txt"),
                    stagedAgent.getParent().toString().getBytes(StandardCharsets.UTF_8));
        }

        Thread outT = pump(child.getInputStream(), "OUT");
        Thread errT = pump(child.getErrorStream(), "ERR");

        Thread acceptor = new Thread(() -> {
            while (running) {
                try {
                    Socket c = ss.accept();
                    Thread reader = new Thread(() -> readConnection(c));
                    reader.setDaemon(true);
                    reader.start();
                } catch (SocketTimeoutException ste) {
                } catch (IOException e) {
                    if (running) sleepQuiet(50);
                    else break;
                }
            }
        }, "jflux-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();

        System.out.println("============================================================");
        System.out.println(" jfluxengine - JAR execution monitor");
        System.out.println(" target:     " + target);
        System.out.println(" log file:   " + runDir.resolve("log_" + LocalDate.now().format(DAY_FMT) + ".log"));
        System.out.println(" to stop:    ./stop   (in another terminal, from the jfluxengine folder)");
        System.out.println("============================================================");
        log.write("=== launch: " + target + " (pid=" + child.pid() + (blockNet ? ", block-net" : "") + ") ===");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Process p = child;
            if (p != null && p.isAlive()) {
                p.destroyForcibly();
            }
            if (stagedAgent != null) {
                deleteStagedAgent(stagedAgent);
            }
            if (log != null) {
                log.write("=== stopped (monitor signal/exit) ===");
            }
        }));

        int exit;
        try {
            exit = child.waitFor();
        } finally {
            running = false;
            try {
                ss.close();
            } catch (IOException ignore) {
            }
        }

        long secs = (System.nanoTime() - t0) / 1_000_000_000L;
        try {
            outT.join(3000);
        } catch (InterruptedException ignore) {
        }
        try {
            errT.join(3000);
        } catch (InterruptedException ignore) {
        }

        synchronized (EMIT_LOCK) {
            flushLast();
        }

        if (!agentConnected) {
            System.out.println("[SYS  ] agent did not connect, jar behavior was not intercepted (Java 11+ required)");
        }
        log.write("=== jar exited, code " + exit + ", duration " + secs + "s ===");
        printSummary(exit, secs);

        Files.deleteIfExists(pointer);
        Files.deleteIfExists(runDir.resolve("child.pid"));
        Files.deleteIfExists(runDir.resolve("monitor.pid"));
        Files.deleteIfExists(runDir.resolve("staged-agent.txt"));
        if (stagedAgent != null) {
            deleteStagedAgent(stagedAgent);
        }

        return 0;
    }

    private static String copyAgentToSafePath(Path agentJar, boolean windows) {
        String tmp = System.getProperty("java.io.tmpdir");
        List<String> bases = new ArrayList<>();
        if (tmp != null) bases.add(tmp);
        if (windows) {
            bases.add("C:\\ProgramData");
            bases.add("C:\\Windows\\Temp");
        } else {
            bases.add("/tmp");
        }
        for (String base : bases) {
            if (base == null || base.indexOf(' ') >= 0 || base.indexOf('\t') >= 0) continue;
            try {
                Path stage = Paths.get(base, "jfluxengine-" + ProcessHandle.current().pid());
                Files.createDirectories(stage);
                Path target = stage.resolve(agentJar.getFileName().toString());
                Files.copy(agentJar, target, StandardCopyOption.REPLACE_EXISTING);
                return target.toString();
            } catch (Exception ignore) {
            }
        }
        return null;
    }

    private static void deleteStagedAgent(Path staged) {
        if (staged == null) return;
        try {
            Files.deleteIfExists(staged);
            try {
                Files.deleteIfExists(staged.getParent());
            } catch (IOException ignore) {
            }
        } catch (IOException ignore) {
        }
    }

    private static Thread pump(InputStream in, String tag) {
        Thread t = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("Picked up JAVA_TOOL_OPTIONS")) continue;
                    emit(tag, line, "");
                }
            } catch (IOException ignore) {
            }
        }, "jflux-pump-" + tag);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void readConnection(Socket s) {
        String myTag = "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (running && (line = br.readLine()) != null) {
                int t = line.indexOf('\t');
                String tag = t < 0 ? line : line.substring(0, t);
                String detail = t < 0 ? "" : line.substring(t + 1);
                if (tag.equals("HELLO")) {
                    agentConnected = true;
                    int n = jvmCount.incrementAndGet();
                    multiJvm = n > 1;
                    String pid = "?";
                    int i = detail.indexOf("pid=");
                    if (i >= 0) {
                        int e = detail.indexOf(' ', i);
                        pid = e < 0 ? detail.substring(i + 4) : detail.substring(i + 4, e);
                    }
                    myTag = " [jvm " + pid + "]";
                    emit("SYS", "monitored JVM started: " + detail, "");
                    continue;
                }
                emit(tag, detail, multiJvm ? myTag : "");
            }
        } catch (IOException ignore) {
        }
    }

    private static void emit(String tag, String detail, String suffix) {
        if (detail == null) detail = "";
        synchronized (EMIT_LOCK) {
            counts.merge(tag, 1L, Long::sum);
            collectStats(tag, detail);
            String ts = LocalTime.now().format(TIME_FMT);
            String prefix = PREFIX.getOrDefault(tag, "[" + tag + "]");
            String line = ts + " " + prefix + " " + detail + suffix;
            if (log != null) {
                log.write(line);
            }

            String sig = prefix + " " + detail + suffix;
            if (sig.equals(lastSig)) {
                lastCount++;
            } else {
                flushLast();
                lastSig = sig;
                lastTs = ts;
                lastCount = 1;
            }
        }
    }

    private static void flushLast() {
        if (lastCount == 1) {
            System.out.println(lastTs + " " + lastSig);
        } else if (lastCount > 1) {
            System.out.println(lastTs + " " + lastSig + "  (x" + lastCount + ")");
        }
        lastSig = "";
        lastTs = "";
        lastCount = 0;
    }

    private static void collectStats(String tag, String detail) {
        switch (tag) {
            case "FILEW":
                written.add(stripVerb(detail));
                break;
            case "FILEC":
                created.add(stripVerb(detail));
                break;
            case "FILED":
                deleted.add(stripVerb(detail));
                break;
            case "DIR":
                dirsMade.add(stripVerb(detail));
                break;
            case "MOVE":
            case "COPY":
                movedOrCopied.add(detail);
                break;
            case "TCP":
            case "UDP":
            case "URL":
            case "HTTP":
                netTargets.add(detail);
                break;
            case "DNSQ":
                dnsNames.add(detail);
                break;
            case "EXEC":
                execs.add(stripVerb(detail));
                break;
            default:
                break;
        }
    }

    private static String stripVerb(String detail) {
        if (detail == null) return "";
        int sp = detail.indexOf(' ');
        return sp > 0 ? detail.substring(sp + 1) : detail;
    }

    private static void printSummary(int exit, long secs) {
        long total = 0;
        for (Long v : counts.values()) total += v;
        System.out.println("============================================================");
        System.out.println(" Summary: exit code " + exit + ", duration " + secs + "s, events: " + total);
        printSet(" files created:        ", created);
        printSet(" files written/edited: ", written);
        printSet(" files deleted:        ", deleted);
        printSet(" folders created:      ", dirsMade);
        printSet(" moved/copied:         ", movedOrCopied);
        printSet(" network (TCP/UDP/HTTP/URL):", netTargets);
        printSet(" DNS lookups:          ", dnsNames);
        printSet(" processes launched:   ", execs);
        System.out.println(" full log: " + (log != null ? log.currentPath() : "-"));
        System.out.println("============================================================");
    }

    private static void printSet(String label, Set<String> s) {
        if (s.isEmpty()) {
            System.out.println(label + " none");
            return;
        }
        System.out.println(label + " " + s.size() + ":");
        int i = 0;
        for (String v : s) {
            if (i++ >= MAX_SUMMARY) {
                System.out.println("   ... and " + (s.size() - MAX_SUMMARY) + " more");
                break;
            }
            System.out.println("   " + v);
        }
    }

    private static void printUsage() {
        System.out.println("jfluxengine - JAR execution monitor (suspicious activity detection)");
        System.out.println();
        System.out.println("Usage: ./start <file.jar> [options]");
        System.out.println();
        System.out.println("Options:");
        System.out.println("  --block-net           block network access of the jar (attempts are still logged)");
        System.out.println("  --jvm-arg <option>    pass a JVM option to the launched jar (e.g. -Xmx512m)");
        System.out.println("  --program-arg <arg>   pass an argument to the program itself (repeatable)");
        System.out.println("  --help                this help");
        System.out.println();
        System.out.println("Instant stop: ./stop (in another terminal, from the jfluxengine folder)");
        System.out.println("Logs: jfluxengine-data/run_<timestamp>/log_YYYY-MM-DD.log");
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
