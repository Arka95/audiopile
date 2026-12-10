package com.audiopile.app.recommendations;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Checks reserved foreground capacity and waiter priority without network or native media execution. */
public class RecommendationTransferSlotsTest {
    @Test public void twoBackgroundTransfersReserveThirdSlotAndExplicitWaiterOvertakesNewBackground() throws Exception {
        var slots = new RecommendationTransferSlots();
        var workers = Executors.newFixedThreadPool(2);
        var backgroundWaiting = new CountDownLatch(1);
        var explicitWaiting = new CountDownLatch(1);
        try (var backgroundOne = slots.enter(true, () -> {});
             var backgroundTwo = slots.enter(true, () -> {});
             var foregroundOne = slots.enter(false, () -> {})) {
            var background = workers.submit(() -> slots.enter(true, backgroundWaiting::countDown));
            assertTrue(backgroundWaiting.await(2, TimeUnit.SECONDS));
            var foreground = workers.submit(() -> slots.enter(false, explicitWaiting::countDown));
            assertTrue(explicitWaiting.await(2, TimeUnit.SECONDS));
            assertFalse(background.isDone());
            assertFalse(foreground.isDone());
            backgroundOne.close();
            try (var foregroundTwo = foreground.get(2, TimeUnit.SECONDS)) {
                assertFalse(background.isDone());
                foregroundOne.close();
                try (var backgroundThree = background.get(2, TimeUnit.SECONDS)) {
                    assertNotNull(backgroundThree);
                }
            }
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS));
        }
    }
}
