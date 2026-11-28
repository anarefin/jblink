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
 * 07 §8: AES-256-GCM tokens and Blnk's format-preserving tokens. Ports Blnk {@code
 * internal/tokenization/tokenization_test.go}; the visible-part vectors were produced by Blnk's own
 * {@code generateTokenWithFormat} with the same key.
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

  // TestTokenizeDetokenize_FormatPreservingMode, TestUTF8FormatPreservation
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "John Doe|Ipqn Oaw",
        "john.doe@example.com|jzmx.hou@otkfaay.xzo",
        "+1-555-123-4567|+1-214-409-2990",
        "Müller|Jüarnt",
        "北京|北京",
        "This is a longer value with more than thirty-two characters 0123456789"
            + "|Ezhm qx j bxxecc foepu hdet fyxe zhmc xtjwbx-ecc foepuhhdet 7418617408"
      })
  void formatPreservingTokensUseBlnksMaskingRules(String original, String visible) {
    String token = tokenizer.tokenizeFormatPreserving(original);

    assertThat(token).startsWith("FPT:" + visible + ":");
    String standard = token.substring(("FPT:" + visible + ":").length());
    assertThat(tokenizer.detokenize(standard)).isEqualTo(original);
    assertThat(tokenizer.detokenize(token)).isEqualTo(original);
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
