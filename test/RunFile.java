import java.nio.file.*;
import lambdac.*;
import lambdac.android.Interpreter;

/** Runs .lmb source with the app's interpreter on the desktop, for comparison with ./lambdac -r. */
public class RunFile {
    public static void main(String[] a) throws Exception {
        String src = Files.readString(Path.of(a[0]));
        int[] status = {0};
        Thread t = new Thread(null, () -> {
            try { new Interpreter(lambdac.Compiler.compile(src, "x").ir(), System.out::println).run(); }
            catch (CompileError e) { System.out.println(e); status[0] = 1; }
            catch (Interpreter.RuntimeError e) { System.out.println("runtime error: " + e.getMessage()); status[0] = 1; }
        }, "run", Interpreter.STACK_BYTES);
        t.start(); t.join();
        System.exit(status[0]);
    }
}
