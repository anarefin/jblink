package com.jblink.ledger.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.NotBlank;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class JblinkDsnPasswordProperties {

  @Property(tries = 200)
  void anyUrlEncodedPasswordSurvivesTheDsnMapping(@ForAll @NotBlank String password) {
    String encoded = URLEncoder.encode(password, StandardCharsets.UTF_8).replace("+", "%20");
    StandardEnvironment env = new StandardEnvironment();
    env.getPropertySources()
        .replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                Map.of("JBLINK_DATA_SOURCE_DNS", "postgres://app:" + encoded + "@db:5432/jblink")));

    new JblinkEnvironmentPostProcessor().postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("spring.datasource.password")).isEqualTo(password);
    assertThat(env.getProperty("spring.datasource.url"))
        .isEqualTo("jdbc:postgresql://db:5432/jblink");
  }
}
