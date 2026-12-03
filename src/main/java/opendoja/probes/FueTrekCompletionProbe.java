package opendoja.probes;

import opendoja.audio.mld.Sampler;
import opendoja.audio.mld.fuetrek.FueTrekSamplerProvider;

import java.lang.reflect.Field;

/** Liveness must distinguish permanently silent sustain from gaps and real release tails. */
public final class FueTrekCompletionProbe {
    public static void main(String[] args) throws Exception {
        Sampler sampler = new FueTrekSamplerProvider().instance(32000);
        check(sampler.isFinished(), "Empty sampler is not finished");
        sampler.bankChange(0, 2);
        sampler.programChange(0, 0);
        sampler.keyOn(0, 0, 1);
        Object[] slots = (Object[]) field(sampler, "voiceSlots").get(sampler);
        Object voice = null;
        for (Object candidate : slots) if (candidate != null) { voice = candidate; break; }
        check(voice != null, "Note did not allocate a real voice");
        Object envelope = field(voice, "envA").get(voice);

        set(envelope, 5, 0, 0, 0, 0);
        check(sampler.isFinished(), "Silent sustained descriptor prevented completion");
        boolean retained = false;
        for (Object candidate : slots) if (candidate == voice) retained = true;
        check(retained, "Liveness check discarded native voice state");

        set(envelope, 5, 1, 0, 0, 0);
        check(!sampler.isFinished(), "Sustain interpolation output was cut off");
        set(envelope, 5, 0, 1, 0, 0);
        check(!sampler.isFinished(), "Nonzero sustain target was cut off");
        set(envelope, 5, 0, 0, 1, 0);
        check(!sampler.isFinished(), "Previous interpolation endpoint was cut off");
        set(envelope, 5, 0, 0, 0, 1);
        check(!sampler.isFinished(), "Pending envelope output was cut off");

        for (int state : new int[]{1, 2, 3, 4, 6, 7}) {
            set(envelope, state, 0, 0, 0, 0);
            check(!sampler.isFinished(), "Transient silence in state " + state + " completed playback");
        }
        set(envelope, 5, 256, 256, 256, 256);
        check(!sampler.isFinished(), "Retained descriptor could not become audible again");
        set(envelope, 0, 0, 0, 0, 0);
        check(sampler.isFinished(), "Off descriptor prevented completion");
        System.out.println("fuetrek-completion-probe-ok");
    }

    private static void set(Object envelope, int state, int current, int target, int previous, int output) throws Exception {
        field(envelope, "state").setInt(envelope, state);
        field(envelope, "value0").setInt(envelope, current);
        field(envelope, "value2").setInt(envelope, target);
        field(envelope, "value4").setInt(envelope, previous);
        field(envelope, "output").setInt(envelope, output);
    }
    private static Field field(Object value, String name) throws Exception {
        Field field = value.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
