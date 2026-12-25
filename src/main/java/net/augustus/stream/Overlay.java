package net.augustus.stream;

import net.minecraft.client.shader.Framebuffer;

interface Overlay {
   boolean isUsable();

   void update(Framebuffer source, int frameWidth, int frameHeight, int x, int y, int width, int height, long now);

   void hide();
}
