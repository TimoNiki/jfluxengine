package jfe;

import java.io.Closeable;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

final class LogFile implements Closeable {

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final Path dir;
    private Writer writer;
    private String day = "";
    private Path current;

    LogFile(Path dir) {
        this.dir = dir;
    }

    synchronized void write(String line) {
        try {
            String today = LocalDate.now().format(DAY_FMT);
            if (!today.equals(day)) {
                closeQuietly();
                current = dir.resolve("log_" + today + ".log");
                writer = Files.newBufferedWriter(current, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                day = today;
            }
            if (writer != null) {
                writer.write(line);
                writer.write('\n');
                writer.flush();
            }
        } catch (IOException e) {
            System.err.println("[jfluxengine] log write error: " + e);
        }
    }

    synchronized String currentPath() {
        return current == null
                ? dir.resolve("log_" + LocalDate.now().format(DAY_FMT) + ".log").toString()
                : current.toString();
    }

    @Override
    public synchronized void close() {
        closeQuietly();
    }

    private void closeQuietly() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignore) {
            }
            writer = null;
        }
    }
}
