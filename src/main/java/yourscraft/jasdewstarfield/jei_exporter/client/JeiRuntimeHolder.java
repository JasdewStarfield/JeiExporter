package yourscraft.jasdewstarfield.jei_exporter.client;

import java.util.Optional;
import mezz.jei.api.runtime.IJeiRuntime;

public final class JeiRuntimeHolder {
    private static IJeiRuntime runtime;

    private JeiRuntimeHolder() {
    }

    public static void setRuntime(IJeiRuntime runtime) {
        JeiRuntimeHolder.runtime = runtime;
    }

    public static void clearRuntime() {
        runtime = null;
    }

    public static Optional<IJeiRuntime> getRuntime() {
        return Optional.ofNullable(runtime);
    }
}
