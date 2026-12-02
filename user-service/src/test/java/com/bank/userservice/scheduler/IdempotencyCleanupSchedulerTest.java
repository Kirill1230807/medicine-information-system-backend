package com.bank.userservice.scheduler;

import com.bank.userservice.repository.IdempotencyRecordRepository;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IdempotencyCleanupSchedulerTest {

    private static final long TTL_HOURS = 24L;
    private static final String LOCK_NAME = "cleanupExpiredIdempotencyRecords";

    @Mock
    private IdempotencyRecordRepository repository;

    @Mock
    private LockProvider lockProvider;

    @Mock
    private SimpleLock simpleLock;

    private IdempotencyCleanupScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new IdempotencyCleanupScheduler(repository, TTL_HOURS);
    }

    // 3a та 3b: наявність анотацій @Scheduled та @SchedulerLock із
    // параметрами блокування на методі.
    @Test
    void cleanupExpiredRecords_hasScheduledAndSchedulerLockAnnotations() throws NoSuchMethodException {
        Method method = IdempotencyCleanupScheduler.class.getMethod("cleanupExpiredRecords");

        assertTrue(method.isAnnotationPresent(Scheduled.class),
                "Метод повинен мати анотацію @Scheduled");

        SchedulerLock lockAnnotation = method.getAnnotation(SchedulerLock.class);
        assertNotNull(lockAnnotation, "Метод повинен бути захищений анотацією @SchedulerLock");
        assertEquals(LOCK_NAME, lockAnnotation.name());
        assertEquals("PT25S", lockAnnotation.lockAtLeastFor());
        assertEquals("PT5M", lockAnnotation.lockAtMostFor());
    }

    // 3b: коли блокування вільне, інстанс захоплює його,
    // видаляє застарілі записи з БД та звільняє блокування.
    @Test
    void cleanupExpiredRecords_whenLockIsFree_executesTaskAndUnlocks() {
        when(lockProvider.lock(any(LockConfiguration.class))).thenReturn(Optional.of(simpleLock));
        when(repository.deleteExpiredRecords(any(Instant.class))).thenReturn(5);

        LockingTaskExecutor executor = new DefaultLockingTaskExecutor(lockProvider);
        LockConfiguration config = new LockConfiguration(
                Instant.now(),
                LOCK_NAME,
                Duration.ofMinutes(5),
                Duration.ofSeconds(25)
        );

        executor.executeWithLock((Runnable) scheduler::cleanupExpiredRecords, config);

        verify(repository, times(1)).deleteExpiredRecords(any(Instant.class));
        verify(simpleLock, times(1)).unlock();
    }


    //  п. 3c: імітація одночасного запуску на двох інстансах сервісу.
    //  Обидва інстанси звертаються до спільного LockProvider, але завдання виконується лише на одному.
    @Test
    void cleanupExpiredRecords_whenTwoInstancesRunConcurrently_onlyOneExecutes() throws InterruptedException {
        AtomicBoolean isLockedInDb = new AtomicBoolean(false);

        LockProvider sharedDbLockProvider = lockConfiguration -> {
            if (isLockedInDb.compareAndSet(false, true)) {
                return Optional.of(() -> {});
            }
            return Optional.empty();
        };

        when(repository.deleteExpiredRecords(any(Instant.class))).thenReturn(3);

        IdempotencyCleanupScheduler instance1 = new IdempotencyCleanupScheduler(repository, TTL_HOURS);
        IdempotencyCleanupScheduler instance2 = new IdempotencyCleanupScheduler(repository, TTL_HOURS);

        LockingTaskExecutor executorInstance1 = new DefaultLockingTaskExecutor(sharedDbLockProvider);
        LockingTaskExecutor executorInstance2 = new DefaultLockingTaskExecutor(sharedDbLockProvider);

        LockConfiguration lockConfig = new LockConfiguration(
                Instant.now(),
                LOCK_NAME,
                Duration.ofMinutes(5),
                Duration.ofSeconds(25)
        );

        CountDownLatch startSignal = new CountDownLatch(1);
        CountDownLatch doneSignal = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        pool.submit(() -> {
            try {
                startSignal.await();
                executorInstance1.executeWithLock((Runnable) instance1::cleanupExpiredRecords, lockConfig);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                doneSignal.countDown();
            }
        });

        pool.submit(() -> {
            try {
                startSignal.await();
                executorInstance2.executeWithLock((Runnable) instance2::cleanupExpiredRecords, lockConfig);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                doneSignal.countDown();
            }
        });

        startSignal.countDown();
        assertTrue(doneSignal.await(5, TimeUnit.SECONDS));
        pool.shutdown();

        verify(repository, times(1)).deleteExpiredRecords(any(Instant.class));
    }
}