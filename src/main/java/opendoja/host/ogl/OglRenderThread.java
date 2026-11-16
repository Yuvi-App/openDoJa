package opendoja.host.ogl;

import com.jogamp.opengl.GLContext;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;

/** Owns native GL contexts, including their release during shutdown and surface switches. */
final class OglRenderThread {
    private static volatile Thread renderThread;
    private static GLContext currentContext;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "opendoja-ogl");
        thread.setDaemon(true);
        thread.setContextClassLoader(OglRenderThread.class.getClassLoader());
        renderThread = thread;
        return thread;
    });

    private OglRenderThread() { }

    static <T> T invoke(Supplier<T> operation) {
        if (Thread.currentThread() == renderThread) return operation.get();
        FutureTask<T> task = new FutureTask<>(operation::get);
        EXECUTOR.execute(task);
        boolean interrupted = false;
        try {
            for (;;) {
                try {
                    return task.get();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } catch (ExecutionException failure) {
                    Throwable cause = failure.getCause();
                    if (cause instanceof RuntimeException runtime) throw runtime;
                    if (cause instanceof Error error) throw error;
                    throw new IllegalStateException(cause);
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static boolean makeCurrent(GLContext context) {
        if (currentContext == context) return true;
        releaseCurrent();
        if (context.makeCurrent() == GLContext.CONTEXT_NOT_CURRENT) return false;
        currentContext = context;
        return true;
    }

    static void releaseCurrent() {
        GLContext previous = currentContext;
        currentContext = null;
        if (previous != null) previous.release();
    }
}
