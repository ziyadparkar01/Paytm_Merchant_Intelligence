package com.example.merchantintelligence.config;

import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Ensures production starts strictly with real user/gateway data by removing any legacy
 * synthetic DEMO_STORE sample records and never seeding sample transactions.
 */
@Configuration
public class DemoDataLoader {

  private static final Logger log = LoggerFactory.getLogger(DemoDataLoader.class);

  @Bean
  CommandLineRunner cleanLegacySampleRecords(TransactionRepository repo, Environment environment) {
    return args -> {
      boolean isTestProfile = Arrays.asList(environment.getActiveProfiles()).contains("test");
      if (isTestProfile) {
        return;
      }

      long legacyCount = repo.countByMerchantId(Transaction.DEFAULT_DEMO_MERCHANT_ID);
      if (legacyCount > 0) {
        long deleted = repo.deleteByMerchantId(Transaction.DEFAULT_DEMO_MERCHANT_ID);
        log.info("Removed {} legacy synthetic {} sample transactions from database.",
            deleted, Transaction.DEFAULT_DEMO_MERCHANT_ID);
      }
    };
  }
}
