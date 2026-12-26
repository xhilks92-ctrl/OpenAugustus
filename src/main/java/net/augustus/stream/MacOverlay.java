package net.augustus.stream;

import com.sun.jna.Function;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import java.awt.Canvas;
import java.awt.Color;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GLContext;

final class MacOverlay implements Overlay {
   private static final long FRAME_INTERVAL = 15_000_000L;
   private static final long CONTENT_QUERY = 50_000_000L;
   private static final long CONTENT_SETTLE = 500_000_000L;
   private static final int GL_BGRA = 0x80E1;
   private static final int GL_UNSIGNED_BYTE = 0x1401;
   private static final long WINDOW_BEHAVIOR = 321L;
   private static final long OVERLAY_LEVEL = 1000L;

   private static Function msgSend;
   private static Pointer selSetSharingType;
   private static Pointer selSetIgnoresMouseEvents;
   private static Pointer selSetHasShadow;
   private static Pointer selSetCollectionBehavior;
   private static Pointer selSetLevel;
   private static Pointer selOrderFrontRegardless;
   private static Pointer selSharingType;

   private final Window window;
   private final Object lock = new Object();
   private final AtomicBoolean repaintQueued = new AtomicBoolean();
   private int contentX;
   private int contentY;
   private int contentWidth;
   private int contentHeight;
   private boolean contentKnown;
   private long lastContentQuery;
   private long contentChangedAt;
   private Canvas canvas;
   private long nsWindow;
   private BufferedImage image;
   private int[] pixels;
   private ByteBuffer readBuffer;
   private IntBuffer readInts;
   private int imageWidth;
   private int imageHeight;
   private volatile boolean active;
   private volatile boolean requestedVisible;
   private volatile boolean visible;
   private volatile int frameX;
   private volatile int frameY;
   private volatile int frameWidth;
   private volatile int frameHeight;
   private int lastX = Integer.MIN_VALUE;
   private int lastY = Integer.MIN_VALUE;
   private int lastWidth = -1;
   private int lastHeight = -1;
   private long lastFrame;
   private int pixelBuffer;
   private long pixelBufferCapacity;
   private boolean readbackPending;
   private boolean readbackUnavailable;
   private volatile boolean nativeReady;
   private int pendingWidth;
   private int pendingHeight;
   private int pendingTargetX;
   private int pendingTargetY;
   private int pendingTargetWidth;
   private int pendingTargetHeight;

   private MacOverlay(Window window) {
      this.window = window;
   }

   static MacOverlay create() {
      if (!Display.isCreated()) {
         return null;
      }

      initObjc();

      MacWindows.WindowInfo game = MacWindows.findGameWindow();
      if (game == null) {
         return null;
      }

      int width = Display.getWidth();
      int height = Display.getHeight();
      if (Math.abs(game.width - width) > 1 || game.height < height) {
         return null;
      }

      final MacOverlay[] created = new MacOverlay[1];
      Runnable task = () -> {
         created[0] = createOnEdt();
      };

      try {
         if (SwingUtilities.isEventDispatchThread()) {
            task.run();
         } else {
            SwingUtilities.invokeAndWait(task);
         }
      } catch (Exception ignored) {
         return null;
      }

      return created[0];
   }

   private static MacOverlay createOnEdt() {
      Window window = new Window((Frame)null);
      window.setFocusableWindowState(false);
      window.setAutoRequestFocus(false);
      window.setAlwaysOnTop(true);
      window.setBackground(Color.BLACK);
      window.setSize(1, 1);

      MacOverlay overlay = new MacOverlay(window);
      overlay.canvas = overlay.new Surface();
      window.add(overlay.canvas);
      window.addNotify();

      try {
         overlay.nsWindow = nsWindowHandle(window);
      } catch (Exception ignored) {
         window.dispose();
         return null;
      }

      if (overlay.nsWindow == 0L) {
         window.dispose();
         return null;
      }

      overlay.prepareNativeProperties();
      return overlay;
   }

   static WindowFallback createWindowFallback() {
      initObjc();
      final long gameWindow = gameWindowHandle();
      if (gameWindow == 0L) {
         return null;
      }

      final int originalSharing = MacThreading.call(() -> sharingType(gameWindow));
      return hidden -> MacThreading.run(() -> setSharingType(gameWindow, hidden ? 0 : originalSharing));
   }

   private static void initObjc() {
      if (msgSend != null) {
         return;
      }

      ObjC objc = ObjC.INSTANCE;
      msgSend = NativeLibrary.getInstance("objc").getFunction("objc_msgSend");
      selSetSharingType = objc.sel_registerName("setSharingType:");
      selSetIgnoresMouseEvents = objc.sel_registerName("setIgnoresMouseEvents:");
      selSetHasShadow = objc.sel_registerName("setHasShadow:");
      selSetCollectionBehavior = objc.sel_registerName("setCollectionBehavior:");
      selSetLevel = objc.sel_registerName("setLevel:");
      selOrderFrontRegardless = objc.sel_registerName("orderFrontRegardless");
      selSharingType = objc.sel_registerName("sharingType");
   }

   @Override
   public boolean isUsable() {
      return this.nsWindow != 0L && this.window.isDisplayable();
   }

   @Override
   public void update(Framebuffer source, int frameWidth, int frameHeight, int x, int y, int width, int height, long now) {
      if (frameWidth <= 0 || frameHeight <= 0 || width <= 0 || height <= 0
         || x < 0 || y < 0 || x + width > frameWidth || y + height > frameHeight) {
         return;
      }

      boolean wasActive = this.active;
      this.active = Display.isActive();
      if (!this.active) {
         this.hide();
         return;
      }

      this.updateContent(now, !wasActive);
      if (!this.contentKnown || now - this.contentChangedAt < CONTENT_SETTLE) {
         this.hide();
         return;
      }

      this.requestedVisible = true;
      if (this.canReadAsync()) {
         this.flushPending();
      }

      int targetX = this.contentX + Math.round((float)x * this.contentWidth / frameWidth);
      int targetY = this.contentY + Math.round((float)y * this.contentHeight / frameHeight);
      int targetWidth = Math.max(1, Math.round((float)width * this.contentWidth / frameWidth));
      int targetHeight = Math.max(1, Math.round((float)height * this.contentHeight / frameHeight));
      boolean moved = targetX != this.frameX || targetY != this.frameY
         || targetWidth != this.frameWidth || targetHeight != this.frameHeight;
      if (this.visible && !moved && now - this.lastFrame < FRAME_INTERVAL) {
         return;
      }

      if (this.canReadAsync() && this.requestRead(source, x, y, width, height, frameHeight, targetX, targetY, targetWidth, targetHeight)) {
         this.lastFrame = now;
         return;
      }

      this.ensureImage(width, height);
      synchronized (this.lock) {
         source.bindFramebuffer(false);
         try {
            this.readBuffer.clear();
            GL11.glReadPixels(x, frameHeight - (y + height), width, height, GL_BGRA, GL_UNSIGNED_BYTE, this.readBuffer);
            for (int row = 0; row < height; row++) {
               this.readInts.position((height - 1 - row) * width);
               this.readInts.get(this.pixels, row * width, width);
            }
         } finally {
            source.unbindFramebuffer();
         }
      }

      this.frameX = targetX;
      this.frameY = targetY;
      this.frameWidth = targetWidth;
      this.frameHeight = targetHeight;
      this.lastFrame = now;
      this.scheduleRepaint();
   }

   private boolean canReadAsync() {
      return !this.readbackUnavailable && GLContext.getCapabilities().OpenGL15;
   }

   private boolean requestRead(Framebuffer source, int x, int y, int width, int height, int frameHeight,
         int targetX, int targetY, int targetWidth, int targetHeight) {
      long bytes = (long)width * (long)height * 4L;
      if (!this.ensurePixelBuffer(bytes)) {
         return false;
      }

      int previousBinding = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
      source.bindFramebuffer(false);
      try {
         GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, this.pixelBuffer);
         GL11.glReadPixels(x, frameHeight - (y + height), width, height, GL_BGRA, GL_UNSIGNED_BYTE, 0L);
      } finally {
         GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousBinding);
         source.unbindFramebuffer();
      }

      this.pendingWidth = width;
      this.pendingHeight = height;
      this.pendingTargetX = targetX;
      this.pendingTargetY = targetY;
      this.pendingTargetWidth = targetWidth;
      this.pendingTargetHeight = targetHeight;
      this.readbackPending = true;
      return true;
   }

   private boolean ensurePixelBuffer(long bytes) {
      if (this.pixelBuffer == 0) {
         int previousBinding = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
         this.pixelBuffer = GL15.glGenBuffers();
         if (this.pixelBuffer == 0) {
            this.readbackUnavailable = true;
            return false;
         }

         GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, this.pixelBuffer);
         GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, bytes, GL15.GL_STREAM_READ);
         GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousBinding);
         this.pixelBufferCapacity = bytes;
         return true;
      }

      if (this.pixelBufferCapacity < bytes) {
         int previousBinding = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
         GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, this.pixelBuffer);
         GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, bytes, GL15.GL_STREAM_READ);
         GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousBinding);
         this.pixelBufferCapacity = bytes;
      }

      return true;
   }

   private void flushPending() {
      if (!this.readbackPending) {
         return;
      }

      this.readbackPending = false;
      int width = this.pendingWidth;
      int height = this.pendingHeight;
      this.ensureImage(width, height);
      int previousBinding = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
      GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, this.pixelBuffer);
      boolean copied = false;
      try {
         ByteBuffer mapped = GL15.glMapBuffer(GL21.GL_PIXEL_PACK_BUFFER, GL15.GL_READ_ONLY, null);
         if (mapped == null) {
            this.readbackUnavailable = true;
            return;
         }

         try {
            IntBuffer ints = mapped.asIntBuffer();
            synchronized (this.lock) {
               for (int row = 0; row < height; row++) {
                  ints.position((height - 1 - row) * width);
                  ints.get(this.pixels, row * width, width);
               }

               this.frameX = this.pendingTargetX;
               this.frameY = this.pendingTargetY;
               this.frameWidth = this.pendingTargetWidth;
               this.frameHeight = this.pendingTargetHeight;
            }
            copied = true;
         } finally {
            GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);
         }
      } finally {
         GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousBinding);
      }

      if (copied) {
         this.scheduleRepaint();
      }
   }

   private void updateContent(long now, boolean force) {
      if (!force && now - this.lastContentQuery < CONTENT_QUERY) {
         return;
      }

      this.lastContentQuery = now;
      MacWindows.WindowInfo game;
      try {
         game = MacWindows.findGameWindow();
      } catch (Throwable ignored) {
         game = null;
      }

      if (game == null) {
         this.contentKnown = false;
         this.contentChangedAt = now;
         return;
      }

      int width = Display.getWidth();
      int height = Display.getHeight();
      int x = game.x;
      int y = game.y + (game.height - height);
      if (!this.contentKnown || Math.abs(x - this.contentX) > 1 || Math.abs(y - this.contentY) > 1
         || width != this.contentWidth || height != this.contentHeight) {
         this.contentX = x;
         this.contentY = y;
         this.contentWidth = width;
         this.contentHeight = height;
         this.contentKnown = true;
         this.contentChangedAt = now;
      }
   }

   private void ensureImage(int width, int height) {
      synchronized (this.lock) {
         if (this.image != null && this.imageWidth == width && this.imageHeight == height) {
            return;
         }

         this.image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
         this.pixels = ((DataBufferInt)this.image.getRaster().getDataBuffer()).getData();
         this.readBuffer = BufferUtils.createByteBuffer(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
         this.readInts = this.readBuffer.asIntBuffer();
         this.imageWidth = width;
         this.imageHeight = height;
      }
   }

   private void scheduleRepaint() {
      if (this.repaintQueued.compareAndSet(false, true)) {
         SwingUtilities.invokeLater(this::onEdtUpdate);
      }
   }

   private void onEdtUpdate() {
      this.repaintQueued.set(false);
      if (!this.requestedVisible || !this.active || !this.window.isDisplayable()) {
         this.setVisible(false);
         return;
      }

      int width = this.frameWidth;
      int height = this.frameHeight;
      if (width <= 0 || height <= 0) {
         this.setVisible(false);
         return;
      }

      if (!this.window.isVisible() && !this.nativeReady) {
         return;
      }

      try {
         if (this.frameX != this.lastX || this.frameY != this.lastY || width != this.lastWidth || height != this.lastHeight) {
            this.window.setBounds(this.frameX, this.frameY, width, height);
            this.lastX = this.frameX;
            this.lastY = this.frameY;
            this.lastWidth = width;
            this.lastHeight = height;
            this.refreshNativeProperties();
         }

         if (!this.window.isVisible()) {
            this.window.setVisible(true);
            this.visible = true;
            this.refreshNativeProperties();
         }

         this.canvas.repaint();
      } catch (Throwable ignored) {
         this.setVisible(false);
      }
   }

   private void setVisible(boolean show) {
      if (this.window.isDisplayable() && this.window.isVisible() != show) {
         this.window.setVisible(show);
      }

      this.visible = show;
   }

   private void prepareNativeProperties() {
      MacThreading.run(() -> {
         this.applyNativeProperties();
         this.nativeReady = true;
      });
   }

   private void refreshNativeProperties() {
      MacThreading.run(() -> {
         this.applyNativeProperties();
         orderFrontRegardless(this.nsWindow);
      });
   }

   private void applyNativeProperties() {
      setSharingType(this.nsWindow, 0);
      setIgnoresMouseEvents(this.nsWindow, true);
      setHasShadow(this.nsWindow, false);
      setCollectionBehavior(this.nsWindow, WINDOW_BEHAVIOR);
      setLevel(this.nsWindow, OVERLAY_LEVEL);
   }

   @Override
   public void hide() {
      this.requestedVisible = false;
      this.readbackPending = false;
      if (!this.visible) {
         return;
      }

      if (SwingUtilities.isEventDispatchThread()) {
         this.setVisible(false);
      } else {
         SwingUtilities.invokeLater(() -> {
            if (!MacOverlay.this.requestedVisible) {
               MacOverlay.this.setVisible(false);
            }
         });
      }
   }

   private boolean paint(Graphics graphics) {
      synchronized (this.lock) {
         if (this.image == null) {
            return false;
         }

         Graphics2D graphics2D = (Graphics2D)graphics;
         Object hint = graphics2D.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
         graphics2D.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
         graphics2D.drawImage(this.image, 0, 0, this.canvas.getWidth(), this.canvas.getHeight(), null);
         if (hint != null) {
            graphics2D.setRenderingHint(RenderingHints.KEY_INTERPOLATION, hint);
         }
      }

      return true;
   }

   private static long nsWindowHandle(Window window) throws Exception {
      Object peer = window.getPeer();
      if (peer == null) {
         window.addNotify();
         peer = window.getPeer();
      }

      if (peer == null) {
         return 0L;
      }

      Object platformWindow = peer.getClass().getMethod("getPlatformWindow").invoke(peer);
      Field pointer = Class.forName("sun.lwawt.macosx.CFRetainedResource").getDeclaredField("ptr");
      pointer.setAccessible(true);
      return pointer.getLong(platformWindow);
   }

   private static long gameWindowHandle() {
      try {
         Method getImplementation = Display.class.getDeclaredMethod("getImplementation");
         getImplementation.setAccessible(true);
         Object implementation = getImplementation.invoke(null);
         Field windowField = implementation.getClass().getDeclaredField("window");
         windowField.setAccessible(true);
         ByteBuffer windowBuffer = (ByteBuffer)windowField.get(implementation);
         Pointer base = Native.getDirectBufferPointer(windowBuffer);
         long window = base.getLong(0L);
         int sharing = MacThreading.call(() -> sharingType(window));
         return sharing >= 0 && sharing <= 2 ? window : 0L;
      } catch (Throwable ignored) {
         return 0L;
      }
   }

   private static void setLevel(long nsWindow, long level) {
      msgSend.invoke(Void.class, new Object[]{Pointer.createConstant(nsWindow), selSetLevel, Long.valueOf(level)});
   }

   private static void orderFrontRegardless(long nsWindow) {
      msgSend.invoke(Void.class, new Object[]{Pointer.createConstant(nsWindow), selOrderFrontRegardless});
   }

   private static void setSharingType(long nsWindow, int sharingType) {
      msgSend.invoke(Void.class, new Object[]{Pointer.createConstant(nsWindow), selSetSharingType, Long.valueOf(sharingType)});
   }

   private static int sharingType(long nsWindow) {
      Object value = msgSend.invoke(Long.class, new Object[]{Pointer.createConstant(nsWindow), selSharingType});
      return value == null ? -1 : ((Number)value).intValue();
   }

   private static void setIgnoresMouseEvents(long nsWindow, boolean ignore) {
      msgSend.invoke(Void.class, new Object[]{Pointer.createConstant(nsWindow), selSetIgnoresMouseEvents, Byte.valueOf((byte)(ignore ? 1 : 0))});
   }

   private static void setHasShadow(long nsWindow, boolean shadow) {
      msgSend.invoke(Void.class, new Object[]{Pointer.createConstant(nsWindow), selSetHasShadow, Byte.valueOf((byte)(shadow ? 1 : 0))});
   }

   private static void setCollectionBehavior(long nsWindow, long behavior) {
      msgSend.invoke(Void.class, new Object[]{Pointer.createConstant(nsWindow), selSetCollectionBehavior, Long.valueOf(behavior)});
   }

   private final class Surface extends Canvas {
      @Override
      public void paint(Graphics graphics) {
         if (!MacOverlay.this.paint(graphics)) {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(0, 0, this.getWidth(), this.getHeight());
         }
      }
   }

   private interface ObjC extends Library {
      ObjC INSTANCE = Native.load("objc", ObjC.class);

      Pointer sel_registerName(String name);
   }
}
