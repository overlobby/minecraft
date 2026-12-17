package com.overlobby.mod.mixin;

import com.overlobby.mod.Hooks;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Tells {@link Hooks} which of our hooks the finished class really calls. Every hook is optional
 * ({@code require = 0}), so that the game starts whatever another mod or a new version changed; this
 * is how we know afterwards. Mixin renames a hook's method, but keeps our name at its end.
 */
public final class Plugin implements IMixinConfigPlugin {
    private static final String OURS = "overlobby$";

    @Override
    public void postApply(String target, ClassNode type, String mixin, IMixinInfo info) {
        for (MethodNode method : type.methods) {
            for (AbstractInsnNode code : method.instructions) {
                if (code instanceof MethodInsnNode call && call.name.contains(OURS)) {
                    Hooks.placed(call.name.substring(call.name.lastIndexOf(OURS) + OURS.length()));
                }
            }
        }
    }

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        return true;
    }

    @Override
    public void acceptTargets(Set<String> ours, Set<String> others) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String target, ClassNode type, String mixin, IMixinInfo info) {}
}
