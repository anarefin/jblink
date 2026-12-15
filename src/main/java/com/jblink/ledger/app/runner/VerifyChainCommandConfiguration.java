package com.jblink.ledger.app.runner;

import com.jblink.ledger.app.config.LedgerProperties;
import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.service.model.ChainReport;
import java.io.PrintStream;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@code --ledger.command=verify-chain} (09 §5, 03 §13; Jblink {@code cmd/verify_chain.go}):
 * replays the ledger's hash chain from genesis and prints one line. The process exits 0 when the
 * chain is intact and {@value #BROKEN_EXIT_CODE} when it diverges, naming the {@code chain_seq} and
 * {@code transaction_id} of the first divergence.
 */
@Configuration(proxyBeanMethods = false)
public class VerifyChainCommandConfiguration {

  static final int BROKEN_EXIT_CODE = 2;

  private static final Logger log = LoggerFactory.getLogger(VerifyChainCommandConfiguration.class);

  /** The command's runner and, through {@link ExitCodeGenerator}, its exit code. */
  static final class VerifyChainCommand implements ApplicationRunner, ExitCodeGenerator {

    private final LedgerProperties ledger;
    private final ChainVerificationService verifier;
    private final PrintStream stdout;
    private final AtomicBoolean broken = new AtomicBoolean();

    VerifyChainCommand(
        LedgerProperties ledger, ChainVerificationService verifier, PrintStream stdout) {
      this.ledger = ledger;
      this.verifier = verifier;
      this.stdout = stdout;
    }

    @Override
    public void run(ApplicationArguments args) {
      if (!ledger.isVerifyChain()) {
        return;
      }
      ChainReport report = verifier.verify();
      if (report.verified()) {
        stdout.printf(
            "chain verified: %d transactions sealed, head %s at chain_seq %d%n",
            report.lastSeq(), report.headHash(), report.lastSeq());
      } else {
        broken.set(true);
        stdout.printf(
            "chain BROKEN at chain_seq %d (transaction %s): %s%n",
            report.brokenSeq(),
            report.brokenTransactionId() == null ? "-" : report.brokenTransactionId(),
            report.reason());
      }
      log.info(
          "Command '{}' verified the hash chain; {}",
          LedgerProperties.VERIFY_CHAIN,
          broken.get() ? "it is BROKEN" : "it is intact");
    }

    @Override
    public int getExitCode() {
      return broken.get() ? BROKEN_EXIT_CODE : 0;
    }
  }

  @Bean
  VerifyChainCommand ledgerVerifyChainCommand(
      LedgerProperties ledger, ChainVerificationService verifier) {
    return new VerifyChainCommand(ledger, verifier, System.out);
  }
}
