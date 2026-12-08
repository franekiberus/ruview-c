import java.nio.file.Files;
import java.nio.file.Paths;
import pl.ruview.c3.RvFrame;

public class ParserTest {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    public static void main(String[] args) throws Exception {
        byte[] b = Files.readAllBytes(Paths.get(args[0]));
        RvFrame f = RvFrame.parse(b, b.length);
        check(f != null && f.node == 7 && f.freqMhz == 2437 && f.rssi == -57 && f.noise == -95);
        check(f.sequence == 0x01020304L && f.amplitude.length == 64 && f.amplitude[0] == 0);
        check(RvFrame.parse(b, b.length - 1) == null);
        check(RvFrame.parse(b, 10) == null);
        b[0] = 0;
        check(RvFrame.parse(b, b.length) == null);
        System.out.println("Java: OK");
    }
}
