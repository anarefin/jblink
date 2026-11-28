package com.jblink.ledger;

import com.jblink.ledger.app.config.LedgerProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.ConfigurableApplicationContext;

/** Ledger service entry point. Sits at the base package so component scan covers every module. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class LedgerApplication {

  public static void main(String[] args) {
    ConfigurableApplicationContext context = SpringApplication.run(LedgerApplication.class, args);
    if (context.getBean(LedgerProperties.class).command() != null) {
      // A CLI command (--ledger.command=...) ran as an ApplicationRunner: exit instead of serving.
      System.exit(SpringApplication.exit(context));
    }
  }
}
