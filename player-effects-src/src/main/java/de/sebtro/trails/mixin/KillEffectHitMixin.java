package de.sebtro.trails.mixin;

import de.sebtro.trails.effect.KillEffects;
import de.sebtro.trails.effect.MaceEffects;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Remembers which entities the local player attacked (kill attribution + mace hits). */
@Mixin(ClientPlayerInteractionManager.class)
public class KillEffectHitMixin {
	@Inject(method = "attackEntity", at = @At("HEAD"))
	private void sebtroTrails$hit(PlayerEntity player, Entity target, CallbackInfo ci) {
		KillEffects.onAttack(target);
		MaceEffects.onAttack(target);
	}
}
