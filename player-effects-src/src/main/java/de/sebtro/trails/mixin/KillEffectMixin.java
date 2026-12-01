package de.sebtro.trails.mixin;

import de.sebtro.trails.effect.KillEffects;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Detects deaths through the server's death entity status (3). */
@Mixin(LivingEntity.class)
public class KillEffectMixin {
	@Inject(method = "handleStatus", at = @At("HEAD"))
	private void sebtroTrails$died(byte status, CallbackInfo ci) {
		if (status == 3) {
			KillEffects.onDeath((LivingEntity) (Object) this);
		}
	}
}
