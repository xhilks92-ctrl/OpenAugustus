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

   private static CleanFramebuffer cleanFrame;
   private static Overlay overlay;
   private static WindowFallback fallback;
   private static boolean pending;
   private static boolean fallbackHidden;
   private static boolean initialized;

   private StreamProof() {
   }

   public static void beforeScreenRender(Minecraft mc) {
      pending = false;
      if (!SUPPORTED || !isClickGui(mc) || !isEnabled()) {
         hideOverlay();
         releaseFallback();
         return;
      }

      if (!initialized) {
         initialize();
      }

      if (overlay != null) {
         try {
            if (overlay.isUsable() && captureClean(mc)) {
               pending = true;
               return;
            }
         } catch (Throwable ignored) {
         }

         dropOverlay(null);
      }

      hideGameWindow();
   }

   public static void beforePresent(Minecraft mc) {
      if (!pending || overlay == null) {
         return;
      }

      Framebuffer source = mc.getRawFramebuffer();
      if (source == null) {
         return;
      }

      try {
         overlay.update(source, source.framebufferWidth, source.framebufferHeight, System.nanoTime());
      } catch (Throwable error) {
         pending = false;
         dropOverlay(error);
         hideGameWindow();
      }
   }

   public static void afterPresent(Minecraft mc) {
      pending = false;
      if (!isClickGui(mc)) {
         hideOverlay();
         releaseFallback();
      }
   }

   public static void onClickGuiClosed() {
      pending = false;
      hideOverlay();
      releaseFallback();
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

   private static void initialize() {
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
