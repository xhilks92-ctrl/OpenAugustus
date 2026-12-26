package net.augustus.stream;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public final class MacThreading {
   private static final Dispatch DISPATCH = Native.load("System", Dispatch.class);
   private static final Pointer MAIN_QUEUE = NativeLibrary.getInstance("System").getGlobalVariableAddress("_dispatch_main_q");
   private static final Map<Long, Runnable> TASKS = new ConcurrentHashMap<>();
   private static final AtomicLong IDS = new AtomicLong();
   private static final DispatchCallback CALLBACK = new DispatchCallback() {
      @Override
      public void invoke(Pointer context) {
         Runnable task = TASKS.remove(Pointer.nativeValue(context));
         if (task != null) {
            try {
               task.run();
            } catch (Throwable error) {
               error.printStackTrace();
            }
         }
      }
   };

   private MacThreading() {
   }

   static void run(Runnable task) {
      long id = IDS.incrementAndGet();
      TASKS.put(id, task);
      try {
         DISPATCH.dispatch_async_f(MAIN_QUEUE, Pointer.createConstant(id), CALLBACK);
      } catch (Throwable error) {
         TASKS.remove(id);
         throw error;
      }
   }

   static <T> T call(Callable<T> callable) {
      if ("AppKit Thread".equals(Thread.currentThread().getName())) {
         try {
            return callable.call();
         } catch (Exception error) {
            throw new RuntimeException(error);
         }
      }

      final Object[] result = new Object[1];
      final Throwable[] failure = new Throwable[1];
      final CountDownLatch latch = new CountDownLatch(1);
      run(() -> {
         try {
            result[0] = callable.call();
         } catch (Throwable error) {
            failure[0] = error;
         } finally {
            latch.countDown();
         }
      });

      try {
         latch.await();
      } catch (InterruptedException error) {
         Thread.currentThread().interrupt();
         throw new RuntimeException(error);
      }

      if (failure[0] != null) {
         throw new RuntimeException(failure[0]);
      }

      return (T)result[0];
   }

   public interface Dispatch extends Library {
      void dispatch_async_f(Pointer queue, Pointer context, DispatchCallback callback);
   }

   public interface DispatchCallback extends Callback {
      void invoke(Pointer context);
   }
}
