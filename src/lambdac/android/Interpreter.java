package lambdac.android;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.function.Consumer;

import lambdac.Builtins;
import lambdac.Ir;

/**
 * Runs the closure-converted IR directly, because a phone has no gcc or nasm.
 * Behaves like the C back end: same evaluation order, printing and error messages.
 * Values are Double, String or Closure. Tail calls use a loop, so they need no stack.
 */
public final class Interpreter {
    public static final class RuntimeError extends RuntimeException {
        RuntimeError(String m) { super(m, null, false, false); }
    }
    public static final class Stopped extends RuntimeException {
        Stopped() { super("stopped", null, false, false); }
    }

    /** Stack for the thread that calls {@link #run}; recursion depth depends on it. */
    public static final long STACK_BYTES = 256L << 20;

    private static final Double TRUE = 1.0, FALSE = 0.0;
    private static final Object TAIL = new Object();

    private static final class Code { Node body; Closure shared; }
    private static final class Closure {
        final Code code; final Object[] env;
        Closure(Code code, Object[] env) { this.code = code; this.env = env; }
    }

    private abstract static class Node {
        abstract Object eval(Object[] env, Object arg);
        /** Like eval, but may return TAIL with the pending call in tailFn / tailArg. */
        Object tail(Object[] env, Object arg) { return eval(env, arg); }
    }

    private final Ir.Program p;
    private final Consumer<String> out;
    private final Code[] codes;
    private final Object[] globals;
    private volatile boolean stop;
    private Object tailFn, tailArg;

    public Interpreter(Ir.Program p, Consumer<String> out) {
        this.p = p;
        this.out = out;
        globals = new Object[p.globals.size()];
        codes = new Code[p.functions.size()];
        for (int i = 0; i < codes.length; i++) {
            codes[i] = new Code();
            codes[i].shared = new Closure(codes[i], new Object[0]);
        }
        for (Ir.Function f : p.functions) codes[f.id].body = node(f.body);
    }

    public void stop() { stop = true; }

    /** Runs the program; each printed value is passed to the consumer, without a newline. */
    public void run() {
        try {
            for (Ir.Step s : p.steps) {
                if (stop) throw new Stopped();
                if (s instanceof Ir.Define d) globals[d.global().id] = node(d.value()).eval(null, null);
                else out.accept(text(node(((Ir.Evaluate) s).value()).eval(null, null)));
            }
        } catch (StackOverflowError e) {
            throw new RuntimeError("recursion is too deep (use an accumulator)");
        } catch (OutOfMemoryError e) {
            throw new RuntimeError("out of memory");
        }
    }

    private Object apply(Object f, Object a) {
        while (true) {
            if (stop) throw new Stopped();
            if (!(f instanceof Closure c)) throw new RuntimeError("cannot apply a non-function");
            Object r = c.code.body.tail(c.env, a);
            if (r != TAIL) return r;
            f = tailFn;
            a = tailArg;
        }
    }

    private Node node(Ir.Expr e) {
        if (e instanceof Ir.NumConst n) return constant(p.numbers.get(n.index()));
        if (e instanceof Ir.StrConst s) return constant(p.strings.get(s.index()));
        if (e instanceof Ir.Arg) return new Node() { Object eval(Object[] env, Object arg) { return arg; } };
        if (e instanceof Ir.EnvRef r) {
            int slot = r.slot();
            return new Node() { Object eval(Object[] env, Object arg) { return env[slot]; } };
        }
        if (e instanceof Ir.GlobalRef g) {
            int id = g.global().id;
            String name = g.global().name;
            return new Node() {
                Object eval(Object[] env, Object arg) {
                    Object v = globals[id];
                    if (v == null) throw new RuntimeError("'" + name + "' used before its definition");
                    return v;
                }
            };
        }
        if (e instanceof Ir.MakeClosure m) {
            Code code = codes[m.fn().id];
            if (m.captured().isEmpty()) return constant(code.shared);
            Node[] captured = nodes(m.captured());
            return new Node() {
                Object eval(Object[] env, Object arg) {
                    Object[] vals = new Object[captured.length];
                    for (int i = 0; i < vals.length; i++) vals[i] = captured[i].eval(env, arg);
                    return new Closure(code, vals);
                }
            };
        }
        if (e instanceof Ir.Apply a) {
            Node fn = node(a.fn()), x = node(a.arg());
            return new Node() {
                Object eval(Object[] env, Object arg) {
                    Object f = fn.eval(env, arg);
                    return apply(f, x.eval(env, arg));
                }
                Object tail(Object[] env, Object arg) {
                    Object f = fn.eval(env, arg);
                    Object v = x.eval(env, arg);
                    tailFn = f;
                    tailArg = v;
                    return TAIL;
                }
            };
        }
        if (e instanceof Ir.PrimCall c) {
            Builtins.Op op = c.op();
            Node[] args = nodes(c.args());
            Node a = args[0];
            if (op.arity == 1) return new Node() {
                Object eval(Object[] env, Object arg) {
                    Object v = a.eval(env, arg);
                    if (op == Builtins.Op.SHOW) return text(v);
                    out.accept(text(v));
                    return v;
                }
            };
            Node b = args[1];
            return new Node() {
                Object eval(Object[] env, Object arg) {
                    Object x = a.eval(env, arg);
                    return binary(op, x, b.eval(env, arg));
                }
            };
        }
        Ir.IfExpr i = (Ir.IfExpr) e;
        Node c = node(i.cond()), t = node(i.then()), f = node(i.otherwise());
        return new Node() {
            Object eval(Object[] env, Object arg) { return (truthy(c.eval(env, arg)) ? t : f).eval(env, arg); }
            Object tail(Object[] env, Object arg) { return (truthy(c.eval(env, arg)) ? t : f).tail(env, arg); }
        };
    }

    private Node[] nodes(List<Ir.Expr> es) {
        Node[] r = new Node[es.size()];
        for (int i = 0; i < r.length; i++) r[i] = node(es.get(i));
        return r;
    }

    private static Node constant(Object v) {
        return new Node() { Object eval(Object[] env, Object arg) { return v; } };
    }

    private static boolean truthy(Object v) { return !(v instanceof Double d) || d != 0.0; }

    private static double num(Object v) {
        if (v instanceof Double d) return d;
        throw new RuntimeError("arithmetic on a non-number");
    }

    private static Double bool(boolean b) { return b ? TRUE : FALSE; }

    private static boolean same(Object a, Object b) {
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() == y.doubleValue();
        if (a instanceof String) return a.equals(b);
        return a == b;
    }

    private static Object binary(Builtins.Op op, Object a, Object b) {
        switch (op) {
            case ADD: return num(a) + num(b);
            case SUB: return num(a) - num(b);
            case MUL: return num(a) * num(b);
            case DIV: return num(a) / num(b);
            case MOD: return num(a) % num(b);
            case LT: return bool(num(a) < num(b));
            case GT: return bool(num(a) > num(b));
            case LE: return bool(num(a) <= num(b));
            case GE: return bool(num(a) >= num(b));
            case EQ: return bool(same(a, b));
            case NEQ: return bool(!same(a, b));
            case CONCAT: return text(a).concat(text(b));
            default: throw new IllegalStateException(op.name);
        }
    }

    static String text(Object v) {
        if (v instanceof String s) return s;
        if (v instanceof Double d) return number(d);
        return "<function>";
    }

    /** Same result as printf("%.15g") in C. */
    static String number(double d) {
        if (Double.isNaN(d)) return "nan";
        if (Double.isInfinite(d)) return d > 0 ? "inf" : "-inf";
        if (d == 0) return 1 / d < 0 ? "-0" : "0";
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        BigDecimal r = new BigDecimal(d).round(new MathContext(15, RoundingMode.HALF_EVEN)).stripTrailingZeros();
        int exp = r.precision() - r.scale() - 1;
        if (exp >= -4 && exp < 15) return r.toPlainString();
        String digits = r.unscaledValue().abs().toString();
        return (d < 0 ? "-" : "") + digits.charAt(0) + (digits.length() > 1 ? "." + digits.substring(1) : "")
                + "e" + (exp < 0 ? "-" : "+") + (Math.abs(exp) < 10 ? "0" : "") + Math.abs(exp);
    }
}
