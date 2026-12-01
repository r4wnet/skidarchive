package de.sebtro.trails.mixin;

import de.sebtro.trails.effect.KillEffects;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.data.TrackedData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Detects deaths through the synced health value dropping to zero. */
@Mixin(LivingEntity.class)
public abstract class KillEffectHealthMixin {
	@Shadow
	@Final
	private static TrackedData<Float> HEALTH;

	@Shadow
	public abstract float getHealth();

	@Inject(method = "onTrackedDataSet", at = @At("TAIL"))
	private void sebtroTrails$health(TrackedData<?> data, CallbackInfo ci) {
		if (HEALTH.equals(data) && this.getHealth() <= 0.0F) {
			KillEffects.onDeath((LivingEntity) (Object) this);
		}
	}
}
