package com.financialadvisor.transaction.schedulers;

import com.financialadvisor.transaction.model.enums.TransactionSource;
import com.financialadvisor.transaction.model.enums.TransactionType;
import com.financialadvisor.transaction.model.request.TransactionRequest;
import com.financialadvisor.transaction.service.TransactionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * Two independent schedules:

 * 1. Retention purge (1st of month, 12:30 AM) — deletes ALL transactions
 *    older than a rolling 2-month window, then immediately seeds a fresh
 *    batch (5 transactions dated today) so there's no gap before the
 *    next weekly top-up.

 * 2. Weekly top-up (every Monday, 6:00 AM) — adds 3–5 more, spread
 *    across the past 7 days rather than all dated the same day, for a
 *    more realistic spending pattern. Exception: if this Monday happens
 *    to be the 1st of the month, every transaction is dated today only
 *    — spreading backward would place dates before the 2-month window
 *    the retention purge just established a few hours earlier that
 *    same day.

 * Description templates are deliberately styled like real card-processor
 * statement lines — merchant codes, generic descriptors, occasional
 * genuinely ambiguous entries — rather than clean brand names.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DemoDataSeedingJob {

    private final TransactionService transactionService;
    private final Random random = new Random();

    @Value("${app.demo.seed.user-ids:}")
    private List<UUID> seededUserIds;

    private static final int RETENTION_MONTHS = 2;
    private static final int INITIAL_SEED_COUNT = 5;
    private static final int SPREAD_WINDOW_DAYS = 7;

    private static final List<SeedTemplate> TEMPLATES = List.of(

            new SeedTemplate("SQ *WHOLEFDS MKT 4471", 40, 120),
            new SeedTemplate("TRADER JOES #0284", 25, 80),
            new SeedTemplate("KROGER FUEL #2210", 25, 75),
            new SeedTemplate("PUBLIX SUPER MARKETS", 30, 95),


            new SeedTemplate("TST* CHIPOTLE 00214", 10, 25),
            new SeedTemplate("SQ *STARBUCKS 88213", 5, 12),
            new SeedTemplate("DOORDASH*OLIVEGARDEN", 25, 65),
            new SeedTemplate("MCDONALD'S F32891", 8, 16),
            new SeedTemplate("PANERA BREAD #04471", 9, 22),


            new SeedTemplate("UBER *TRIP HELP.UBER.COM", 8, 40),
            new SeedTemplate("LYFT   *RIDE THU 2PM", 6, 32),
            new SeedTemplate("SHELL OIL 5741009900", 30, 65),
            new SeedTemplate("CHEVRON/HAYS 00847", 28, 60),
            new SeedTemplate("METRO TRANSIT AUTOLOAD", 20, 40),


            new SeedTemplate("AMC 34TH ST 14 #8802", 15, 42),
            new SeedTemplate("STEAMGAMES.COM 4127", 5, 60),
            new SeedTemplate("TICKETMASTER INC", 45, 180),
            new SeedTemplate("DAVE & BUSTERS 0912", 20, 55),


            new SeedTemplate("PSEG CO ONLINE PYMT", 60, 180),
            new SeedTemplate("COMCAST CABLE COMM", 55, 110),
            new SeedTemplate("VERIZON WIRELESS PMT", 45, 95),
            new SeedTemplate("CITY WATER UTIL DEPT", 20, 55),


            new SeedTemplate("CVS/PHARM #04471 Q03", 10, 60),
            new SeedTemplate("WALGREENS #3312", 8, 45),
            new SeedTemplate("QUEST DIAGNOSTICS", 30, 120),
            new SeedTemplate("DR SMITH FAMILY MED", 40, 200),


            new SeedTemplate("AMAZON.COM*2K3F94LT1", 15, 220),

            new SeedTemplate("TARGET 00042891", 20, 140),
            new SeedTemplate("WM SUPERCENTER #1832", 15, 130),

            new SeedTemplate("BEST BUY 00312", 40, 350),
            new SeedTemplate("ZARA USA 00891", 35, 150),


            new SeedTemplate("DELTA AIR 0067234891", 150, 550),
            new SeedTemplate("MARRIOTT HOTELS #4471", 120, 400),
            new SeedTemplate("EXPEDIA 8477392910", 200, 700),
            new SeedTemplate("HERTZ RENT-A-CAR", 80, 250),


            new SeedTemplate("COURSERA INC", 39, 79),
            new SeedTemplate("UDEMY ONLINE COURSE", 15, 90),
            new SeedTemplate("PEARSON EDU PAYMENT", 60, 250),


            new SeedTemplate("NETFLIX.COM", 15, 23),
            new SeedTemplate("SPOTIFY USA", 10, 17),
            new SeedTemplate("YOUTUBE PREMIUM", 14, 14),
            new SeedTemplate("ADOBE  *CREATIVE CLD", 20, 60),


            new SeedTemplate("GREAT CLIPS #0412", 20, 45),
            new SeedTemplate("PLANET FITNESS #8842", 10, 25),
            new SeedTemplate("SEPHORA 00214", 20, 90),
            new SeedTemplate("ULTA BEAUTY #1120", 15, 75),


            new SeedTemplate("PAYPAL *MISC PURCHASE", 10, 200),
            new SeedTemplate("VENMO PAYMENT - J DOE", 10, 150),
            new SeedTemplate("SQUARE *GENERAL STORE", 8, 120),
            new SeedTemplate("APPLE.COM/BILL", 1, 20)
    );

    @Scheduled(cron = "0 30 0 1 * *") // 12:30 AM on the 1st — clear before the day's top-up runs
    public void purgeOldDataAndReseed() {
        LocalDate cutoff = YearMonth.now().minusMonths(RETENTION_MONTHS - 1).atDay(1);
        LocalDate today = LocalDate.now();
        log.info("Purging transactions before {} for {} seeded accounts", cutoff, seededUserIds.size());

        Flux.fromIterable(seededUserIds)
                .flatMap(userId -> transactionService.deleteTransactionsBefore(userId, cutoff)
                        .then(Mono.defer(() -> generateBatch(userId, today).then())))
                .doOnComplete(() -> log.info("Retention purge + immediate reseed complete, cutoff={}", cutoff))
                .subscribe();
    }

    @Scheduled(cron = "0 0 6 ? * MON") // 6:00 AM every Monday
    public void weeklyTopUp() {
        LocalDate today = LocalDate.now();
        int count = 3 + random.nextInt(3);
        log.info("Weekly demo data top-up for {} accounts, spreading {} transactions across the past {} days " +
                "(anchor date={})", seededUserIds.size(), count, SPREAD_WINDOW_DAYS, today);

        Flux.fromIterable(seededUserIds)
                .flatMap(userId -> generateSpreadBatch(userId, today, count))
                .doOnComplete(() -> log.info("Weekly top-up complete"))
                .subscribe();
    }

    /**
     * Dates each transaction independently within the past
     * SPREAD_WINDOW_DAYS days (today included), rather than clustering
     * everything on one day — closer to how real spending actually
     * looks. Skipped on the 1st of the month; see class-level javadoc
     * for why.
     */
    private Flux<?> generateSpreadBatch(UUID userId, LocalDate today, int count) {
        boolean isFirstOfMonth = today.getDayOfMonth() == 1;

        return Flux.range(0, count)
                .map(i -> {
                    LocalDate txDate = isFirstOfMonth
                            ? today
                            : today.minusDays(random.nextInt(SPREAD_WINDOW_DAYS));
                    return buildRequestForDate(txDate);
                })
                .flatMap(request -> transactionService.createTransaction(request, userId, TransactionSource.SEEDING));
    }

    /**
     * Used only by the retention-purge reseed — every transaction dated
     * today, deliberately, since this runs immediately after wiping
     * everything before the new 2-month window and needs to establish
     * fresh data right at that boundary, not spread backward across it.
     */
    private Flux<?> generateBatch(UUID userId, LocalDate today) {
        return Flux.range(0, DemoDataSeedingJob.INITIAL_SEED_COUNT)
                .map(i -> buildRequestForDate(today))
                .flatMap(request -> transactionService.createTransaction(request, userId, TransactionSource.SEEDING));
    }

    private TransactionRequest buildRequestForDate(LocalDate date) {
        SeedTemplate template = TEMPLATES.get(random.nextInt(TEMPLATES.size()));

        BigDecimal amount = BigDecimal.valueOf(
                template.minAmount + random.nextDouble() * (template.maxAmount - template.minAmount)
        ).setScale(2, RoundingMode.HALF_UP);

        return TransactionRequest.builder()
                .description(template.merchant)
                .amount(amount)
                .type(TransactionType.EXPENSE)
                .date(date)
                .notes(null)
                .build();
    }

    private record SeedTemplate(String merchant, double minAmount, double maxAmount) {}
}