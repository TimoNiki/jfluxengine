import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

public class TestMal {

    public static void main(String[] args) throws Exception {
        System.out.println("[test] demo jar started");

        Path d = Paths.get("jflux_test_data");
        Files.createDirectories(d);
        Files.createDirectories(d.resolve("sub"));

        Files.writeString(d.resolve("a.txt"), "line 1\n");
        try (PrintWriter pw = new PrintWriter(new FileWriter(d.resolve("a.txt").toFile(), true))) {
            pw.println("appended via FileWriter");
        }
        Files.writeString(d.resolve("a.txt"), "overwritten via Files.writeString\n");
        Files.copy(d.resolve("a.txt"), d.resolve("sub/copy.txt"), StandardCopyOption.REPLACE_EXISTING);
        Files.move(d.resolve("sub/copy.txt"), d.resolve("sub/moved.txt"));
        Files.delete(d.resolve("sub/moved.txt"));
        try (RandomAccessFile raf = new RandomAccessFile(d.resolve("raf.bin").toFile(), "rw")) {
            raf.writeInt(0xCAFEBABE);
        }
        Path tmp = Files.createTempFile("jflux_demo", ".tmp");
        Files.delete(tmp);

        System.out.println("[test] DNS + network...");
        try {
            InetAddress.getByName("example.com");
        } catch (Exception e) {
            System.out.println("[test] dns err: " + e);
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("example.com", 80), 3000);
            System.out.println("[test] tcp ok");
        } catch (Exception e) {
            System.out.println("[test] tcp err: " + e);
        }
        try {
            HttpClient cl = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            HttpRequest rq = HttpRequest.newBuilder(URI.create("http://example.com/")).GET().build();
            HttpResponse<String> resp = cl.send(rq, HttpResponse.BodyHandlers.ofString());
            System.out.println("[test] http status " + resp.statusCode());
        } catch (Exception e) {
            System.out.println("[test] http err: " + e);
        }

        System.out.println("[test] spawning subprocess...");
        try {
            new ProcessBuilder("ls", "-la").start();
        } catch (Exception e) {
            System.out.println("[test] proc err: " + e);
        }

        if (args.length > 0 && args[0].equals("loop")) {
            System.out.println("[test] loop mode: running forever (stop it with ./stop)");
            int i = 0;
            while (true) {
                Thread.sleep(1000);
                Files.writeString(d.resolve("tick.txt"), "tick " + (i++) + "\n");
            }
        }
        System.out.println("[test] done, exiting");
    }
}
