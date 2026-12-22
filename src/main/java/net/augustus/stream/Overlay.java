package net.augustus.stream;

import net.minecraft.client.shader.Framebuffer;

interface Overlay {
   boolean isUsable();

   void update(Framebuffer source, int width, int height, long now);

   void hide();
}
