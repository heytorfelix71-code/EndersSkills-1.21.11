package dev.enderskills.mixin.client;

import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;

/** Live portals move the camera behind the far portal for one extra drawing of the world, then put it back exactly. */
@Mixin(Camera.class)
public interface CameraAccessor {
	@Invoker("setPosition")
	void enderskills$setPosition(Vec3 pos);

	@Invoker("setRotation")
	void enderskills$setRotation(float yaw, float pitch);

	@Accessor("detached")
	void enderskills$setDetached(boolean detached);

	@Accessor("forwards")
	Vector3f enderskills$forwards();

	@Accessor("up")
	Vector3f enderskills$up();

	@Accessor("left")
	Vector3f enderskills$left();
}
