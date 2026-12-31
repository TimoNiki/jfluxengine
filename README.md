# jfluxengine 26.1

First public release of **jfluxengine** — a lightweight CLI tool that runs a JAR file under observation
and logs everything it does in real time: files and folders it creates, edits or deletes, network
connections and DNS lookups it makes, and subprocesses it launches.

## Highlights

- **File & folder monitoring** — every create, write/append, read, delete, rename/copy and permission change
- **Network visibility** — TCP/UDP connections, DNS lookups with resolved IPs, HTTP requests (`java.net.http`), opened URLs
- **Process tracking** — subprocess launches (`ProcessBuilder` / `Runtime.exec`)
- **Console + log file** — every action is printed with timestamps and written to `log_YYYY-MM-DD.log`,
  with a summary when the jar exits; runs of identical events are collapsed as `line (xN)`
- **Instant stop** — `./stop` kills the analyzed jar immediately from another terminal
- **Network blocking** — `--block-net` blocks every network attempt (attempts are still logged)
- **Nested JVMs are monitored too** — if the jar launches `java` inside itself, the child JVM is hooked automatically
- **The jar's own output is piped through** — its stdout/stderr is shown and logged as well

## Quick start

    ./start path/to/file.jar        # run & monitor
    ./stop                          # instant stop from another terminal

| Option | Meaning |
|---|---|
| `--block-net` | block network access of the jar (attempts are still logged) |
| `--jvm-arg <option>` | pass a JVM option to the target jar (e.g. `-Xmx512m`) |
| `--program-arg <arg>` | pass an argument to the program itself (repeatable) |

Try it right away: `./start demo/TestMal.jar` — the demo jar creates files, makes network requests
and spawns a subprocess, so you can see everything jfluxengine captures.

## Requirements

- Java 11+ (the same `java` that is in PATH)
- No other dependencies: two jars and the launcher scripts, or build from source with `source/build.sh`

## How it works

The target JAR is started in a separate JVM with a Java agent (`-javaagent`). The agent hooks the
file/network/process APIs (`java.io`, `java.nio.file`, `java.net`, `java.net.http`, `ProcessBuilder`)
inside the JVM and streams events to the monitor process over localhost.

## Known limitations

- **This is not a sandbox.** The analyzed jar runs with your real privileges and really touches your
  file system. For dangerous samples, run it only inside a virtual machine or container.
- Interception happens at the JVM level: activity through JNI/native code is not visible.
- Malware purpose-built against jfluxengine may try to detect or evade the agent.
- Logs are stored next to the program (`jfluxengine-data/`) — copy them right away for important
  investigations.

Please use this tool only for analyzing files you are authorized to analyze.
