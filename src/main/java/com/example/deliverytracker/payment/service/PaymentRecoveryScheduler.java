package com.example.deliverytracker.payment.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class PaymentRecoveryScheduler {

    private final PaymentRecoveryService paymentRecoveryService;

    @Scheduled(
            initialDelayString = "${deliverytracker.payment.recovery.scheduler.initial-delay-ms:30000}",
            fixedDelayString = "${deliverytracker.payment.recovery.scheduler.fixed-delay-ms:60000}"
    )
    public void recoverPayments() {

        log.info("결제 복구 스케줄러 실행");

        try {

            paymentRecoveryService.recoverStalePayments();

        } catch (Exception e) {

            log.error("결제 복구 스케줄러 실행 중 오류 발생", e);
        }

        log.info("결제 복구 스케줄러 종료");
    }
}