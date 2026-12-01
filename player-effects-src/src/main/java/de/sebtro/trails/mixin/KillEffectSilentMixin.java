package de.sebtro.trails.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import de.sebtro.trails.effect.KillEffects;
import net.minecraft.entity.LightningEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Mutes the thunder of lightning bolts spawned by the kill effect. */
@Mixin(LightningEntity.class)
public class KillEffectSilentMixin {
	@WrapOperation(
			method = "tick",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/World;playSoundClient(DDDLnet/minecraft/sound/SoundEvent;Lnet/minecraft/sound/SoundCategory;FFZ)V"
			)
	)
	private void sebtroTrails$silent(World world, double x, double y, double z, SoundEvent sound, SoundCategory category,
			float volume, float pitch, boolean useDistance, Operation<Void> original) {
		if (!KillEffects.SILENT_LIGHTNING.contains(this)) {
			original.call(world, x, y, z, sound, category, volume, pitch, useDistance);
		}
	}
}
