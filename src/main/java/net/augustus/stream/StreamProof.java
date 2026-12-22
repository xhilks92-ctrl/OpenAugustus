package net.augustus.stream;

import java.util.Locale;
import net.augustus.ClientManagers;
import net.augustus.clickgui.ClickGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.GL11;

public final class StreamProof {
   private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
   private static final boolean MACOS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
   private static final boolean SUPPORTED = WINDOWS || MACOS;
   private static final int COLOR_ATTACHMENT0 = 0x8CE0;
   private static final int TEXTURE_BINDING = 0x8069;
   private static final int READ_BUFFER = 0x0C02;
   private static final int HUD_MARGIN = 24;

   private static CleanFramebuffer cleanFrame;
   private static CleanFramebuffer hudBackdrop;
   private static Overlay overlay;
   private static WindowFallback fallback;
   private static boolean pending;
   private static boolean fallbackHidden;
   private static boolean initialized;
   private static boolean hudUnavailable;
   private static boolean hudProtect;
   private static boolean hudRegionValid;
   private static int hudX;
   private static int hudY;
   private static int hudWidth;
   private static int hudHeight;
   private static int hudFrameWidth;
   private static int hudFrameHeight;

   private StreamProof() {
   }

   public static void beforeHud(Minecraft mc) {
      hudProtect = false;
      hudRegionValid = false;
      if (!SUPPORTED || !isEnabled() || hudUnavailable || mc.theWorld == null || mc.gameSettings.showDebugInfo) {
         return;
      }

      if (mc.gameSettings.hideGUI && mc.currentScreen == null) {
         return;
      }

      if (ClientManagers.moduleManager == null || ClientManagers.moduleManager.arrayList == null
         || !ClientManagers.moduleManager.arrayList.isToggled()) {
         return;
      }

      try {
         if (!FramebufferCopy.supported()) {
            return;
         }

         if (!initialized) {
            ensureOverlay();
         }

         if (overlay == null || !overlay.isUsable()) {
            return;
         }

         Framebuffer source = mc.getRawFramebuffer();
         if (source == null || source.framebufferWidth <= 0 || source.framebufferHeight <= 0) {
            return;
         }

         if (hudBackdrop == null || hudBackdrop.framebufferWidth != source.framebufferWidth
            || hudBackdrop.framebufferHeight != source.framebufferHeight) {
            if (hudBackdrop != null) {
               hudBackdrop.deleteFramebuffer();
            }

            hudBackdrop = new CleanFramebuffer(source.framebufferWidth, source.framebufferHeight);
         }

         FramebufferCopy.copy(source, hudBackdrop);
         hudFrameWidth = source.framebufferWidth;
         hudFrameHeight = source.framebufferHeight;
         hudProtect = true;
      } catch (Throwable error) {
         hudUnavailable = true;
         report(error);
      }
   }

   public static void setHudRegion(int x, int y, int width, int height) {
      if (!hudProtect || width <= 0 || height <= 0) {
         return;
      }

      int left = Math.max(0, x - HUD_MARGIN);
      int top = Math.max(0, y - HUD_MARGIN);
      int right = Math.min(hudFrameWidth, x + width + HUD_MARGIN);
      int bottom = Math.min(hudFrameHeight, y + height + HUD_MARGIN);
      if (right <= left || bottom <= top) {
         return;
      }

      hudX = left;
      hudY = top;
      hudWidth = right - left;
      hudHeight = bottom - top;
      hudRegionValid = true;
   }

   public static void beforeScreenRender(Minecraft mc) {
      pending = false;
      if (!SUPPORTED || !isEnabled()) {
         hideOverlay();
         releaseFallback();
         return;
      }

      if (mc.theWorld == null) {
         hudProtect = false;
         hudRegionValid = false;
      }

      if (!isClickGui(mc)) {
         releaseFallback();
         return;
      }

      if (!initialized) {
         ensureOverlay();
      }

      if (overlay == null) {
         hideGameWindow();
         return;
      }

      try {
         if (overlay.isUsable() && captureClean(mc)) {
            pending = true;
         }
      } catch (Throwable ignored) {
      }

      if (!pending) {
         dropOverlay(null);
         hideGameWindow();
      }
   }

   public static void beforePresent(Minecraft mc) {
      if (overlay == null) {
         pending = false;
         return;
      }

      if (!SUPPORTED || !isEnabled()) {
         pending = false;
         hideOverlay();
         releaseFallback();
         return;
      }

      Framebuffer source = mc.getRawFramebuffer();
      if (source == null) {
         return;
      }

      if (!isClickGui(mc)) {
         pending = false;
      }

      boolean clickGui = isClickGui(mc) && pending && cleanFrame != null;
      boolean protect = hudProtect && hudRegionValid && hudBackdrop != null;
      long now = System.nanoTime();
      try {
         if (clickGui) {
            overlay.update(
               source, source.framebufferWidth, source.framebufferHeight,
               0, 0, source.framebufferWidth, source.framebufferHeight, now
            );
            if (protect) {
               FramebufferCopy.copy(hudBackdrop, cleanFrame, hudX, hudY, hudWidth, hudHeight);
            }
         } else if (protect) {
            overlay.update(
               source, source.framebufferWidth, source.framebufferHeight,
               hudX, hudY, hudWidth, hudHeight, now
            );
            FramebufferCopy.copy(hudBackdrop, source, hudX, hudY, hudWidth, hudHeight);
         } else {
            overlay.hide();
         }
      } catch (Throwable error) {
         pending = false;
         dropOverlay(error);
         if (clickGui) {
            hideGameWindow();
         }
      }
   }

   public static void afterPresent(Minecraft mc) {
      pending = false;
      if (!isClickGui(mc)) {
         releaseFallback();
      }
   }

   public static boolean shouldPresentClean() {
      return overlay != null && pending && cleanFrame != null;
   }

   public static Framebuffer getPresentFramebuffer() {
      return cleanFrame;
   }

   public static Framebuffer screenshotFramebuffer(Minecraft mc, Framebuffer fallbackFrame) {
      if (overlay != null && cleanFrame != null && isClickGui(mc) && isEnabled()) {
         return cleanFrame;
      }

      return fallbackFrame;
   }

   private static void ensureOverlay() {
      if (initialized) {
         return;
      }

      initialized = true;
      try {
         overlay = WINDOWS ? WindowsOverlay.create() : MacOverlay.create();
      } catch (Throwable error) {
         report(error);
         overlay = null;
      }

      if (overlay == null) {
         dropOverlay(null);
      }
   }

   private static void dropOverlay(Throwable error) {
      hideOverlay();
      overlay = null;
      if (error != null) {
         report(error);
      }

      try {
         fallback = WINDOWS ? WindowsOverlay.createWindowFallback() : MacOverlay.createWindowFallback();
      } catch (Throwable fallbackError) {
         report(fallbackError);
         fallback = null;
      }
   }

   private static void hideGameWindow() {
      if (fallback != null && !fallbackHidden) {
         try {
            fallback.setHidden(true);
            fallbackHidden = true;
         } catch (Throwable ignored) {
         }
      }
   }

   private static void releaseFallback() {
      if (fallback != null && fallbackHidden) {
         try {
            fallback.setHidden(false);
         } catch (Throwable ignored) {
         }

         fallbackHidden = false;
      }
   }

   private static void hideOverlay() {
      if (overlay != null) {
         try {
            overlay.hide();
         } catch (Throwable ignored) {
         }
      }
   }

   private static boolean captureClean(Minecraft mc) {
      Framebuffer source = mc.getRawFramebuffer();
      if (source == null) {
         return false;
      }

      int width = source.framebufferWidth;
      int height = source.framebufferHeight;
      if (width <= 0 || height <= 0 || !OpenGlHelper.isFramebufferEnabled()) {
         return false;
      }

      if (cleanFrame == null || cleanFrame.framebufferWidth != width || cleanFrame.framebufferHeight != height) {
         if (cleanFrame != null) {
            cleanFrame.deleteFramebuffer();
         }

         cleanFrame = new CleanFramebuffer(width, height);
      }

      source.bindFramebuffer(false);
      int previousTexture = GL11.glGetInteger(TEXTURE_BINDING);
      int previousReadBuffer = GL11.glGetInteger(READ_BUFFER);
      GlStateManager.bindTexture(cleanFrame.framebufferTexture);
      GL11.glReadBuffer(COLOR_ATTACHMENT0);
      GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
      GlStateManager.bindTexture(previousTexture);
      GL11.glReadBuffer(previousReadBuffer);
      return true;
   }

   private static boolean isClickGui(Minecraft mc) {
      return mc.currentScreen instanceof ClickGuiScreen;
   }

   private static boolean isEnabled() {
      return SUPPORTED && ClientManagers.moduleManager != null
         && ClientManagers.moduleManager.clickGui != null
         && ClientManagers.moduleManager.clickGui.streamProof.getValue();
   }

   private static void report(Throwable error) {
      System.err.println("[StreamProof] " + error);
   }
}
