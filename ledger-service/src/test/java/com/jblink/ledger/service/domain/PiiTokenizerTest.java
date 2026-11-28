package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 07 §8: AES-256-GCM tokens and Jblink's format-preserving tokens. Ports Jblink {@code
 * internal/tokenization/tokenization_test.go}.
 */
class PiiTokenizerTest {

  static final byte[] KEY = "0123456789ABCDEF0123456789ABCDEF".getBytes(StandardCharsets.UTF_8);
  static final byte[] OTHER_KEY =
      "ZYXWVUTSRQPONMLKJIHGFEDCBA987654".getBytes(StandardCharsets.UTF_8);

  final PiiTokenizer tokenizer = PiiTokenizer.withKey(KEY, new SecureRandom());

  // TestNewTokenizationService / TestInvalidKeySize
  @ParameterizedTest
  @ValueSource(ints = {0, 16, 31, 33, 64})
  void onlyA32ByteKeyIsAccepted(int size) {
    assertThatThrownBy(() -> PiiTokenizer.withKey(new byte[size], new SecureRandom()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("0123");
  }

  // TestTokenizeDetokenize_StandardMode
  @ParameterizedTest
  @ValueSource(
      strings = {"John Doe", "john.doe@example.com", "+1-555-123-4567", "12345", "", "Café 北京"})
  void standardTokensRoundTrip(String original) {
    String token = tokenizer.tokenize(original);

    assertThat(token).isNotEqualTo(original).doesNotStartWith("FPT:");
    assertThat(tokenizer.detokenize(token)).isEqualTo(original);
  }

  @Test
  void aStandardTokenIsBase64OfNonceCiphertextAndTag() {
    byte[] raw = Base64.getDecoder().decode(tokenizer.tokenize("abcde"));

    assertThat(raw).hasSize(12 + 5 + 16);
  }

  @Test
  void theNonceIsRandomSoEqualValuesGiveDifferentTokens() {
    assertThat(tokenizer.tokenize("same")).isNotEqualTo(tokenizer.tokenize("same"));
  }

  // TestTokenizeDetokenize_FormatPreservingMode, TestUTF8FormatPreservation, with two changes
  // from Jblink (security review): every letter or digit is masked, not only ASCII ones, and the
  // HMAC
  // key is HKDF-SHA256(data key, info "jblink-ledger/fpt-hmac/v1") rather than the AES key. The
  // expected values come from an independent Python implementation of those rules.
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "John Doe|Hypn Jux",
        "john.doe@example.com|eqrh.eca@uhxyodl.nky",
        "+1-555-123-4567|+6-398-503-0749",
        "Müller|Btifnq",
        "北京|ty",
        "москва|ufftyr",
        "٣٤٥-12|372-72",
        "This is a longer value with more than thirty-two characters 0123456789"
            + "|Dewd kc v rnqesl eiicn xmqz xrcg ewdk cvvirn-esl eiicnqxmqz 5528940522"
      })
  void formatPreservingTokensMaskEveryLetterAndDigit(String original, String visible) {
    String token = tokenizer.tokenizeFormatPreserving(original);

    assertThat(token).startsWith("FPT:" + visible + ":");
    String standard = token.substring(("FPT:" + visible + ":").length());
    assertThat(tokenizer.detokenize(standard)).isEqualTo(original);
    assertThat(tokenizer.detokenize(token)).isEqualTo(original);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Müller", "北京", "москва", "José Ñúñez", "٣٤٥", "Ωmega"})
  void noLetterOrDigitOfTheValueSurvivesInTheVisiblePart(String original) {
    String token = tokenizer.tokenizeFormatPreserving(original);
    String visible = token.substring(4, token.lastIndexOf(':'));

    assertThat(visible.codePointCount(0, visible.length()))
        .isEqualTo(original.codePointCount(0, original.length()));
    assertThat(visible.codePoints().filter(Character::isLetterOrDigit)).allMatch(c -> c < 128);
    assertThat(visible).doesNotContain(original);
  }

  // TestDetokenize_InvalidToken
  @ParameterizedTest
  @ValueSource(strings = {"not base64!", "AAAA", "FPT:abc", "FPT:abc:!!!"})
  void malformedTokensAreRefused(String token) {
    assertThatThrownBy(() -> tokenizer.detokenize(token))
        .isInstanceOf(PiiTokenizer.InvalidTokenException.class);
  }

  @Test
  void aTamperedTokenIsDetected() {
    byte[] raw = Base64.getDecoder().decode(tokenizer.tokenize("secret value"));
    raw[raw.length - 1] ^= 1;
    String tampered = Base64.getEncoder().encodeToString(raw);

    assertThatThrownBy(() -> tokenizer.detokenize(tampered))
        .isInstanceOf(PiiTokenizer.InvalidTokenException.class)
        .hasMessageNotContaining("secret");
  }

  @Test
  void aTamperedCiphertextInsideAFormatPreservingTokenIsDetected() {
    String token = tokenizer.tokenizeFormatPreserving("Jane");
    int split = token.lastIndexOf(':');
    byte[] raw = Base64.getDecoder().decode(token.substring(split + 1));
    raw[13] ^= 1;
    String tampered = token.substring(0, split + 1) + Base64.getEncoder().encodeToString(raw);

    assertThatThrownBy(() -> tokenizer.detokenize(tampered))
        .isInstanceOf(PiiTokenizer.InvalidTokenException.class);
  }

  // 07 §3: a token never opens under another tenant's key.
  @Test
  void aTokenDoesNotOpenUnderAnotherKey() {
    PiiTokenizer other = PiiTokenizer.withKey(OTHER_KEY, new SecureRandom());
    String token = tokenizer.tokenizeFormatPreserving("John Doe");

    assertThatThrownBy(() -> other.detokenize(token))
        .isInstanceOf(PiiTokenizer.InvalidTokenException.class);
  }

  @Test
  void tokenizingCopiesTheKeySoTheCallerMayWipeIt() {
    byte[] key = KEY.clone();
    PiiTokenizer copy = PiiTokenizer.withKey(key, new SecureRandom());
    java.util.Arrays.fill(key, (byte) 0);

    assertThat(tokenizer.detokenize(copy.tokenize("x"))).isEqualTo("x");
  }
}
