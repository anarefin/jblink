package com.jblink.ledger.web.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverter;
import io.swagger.v3.core.converter.ModelConverterContext;
import io.swagger.v3.core.jackson.ModelResolver;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.Schema;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Makes the generated schemas match the JSON the API really writes (05 API-2, API-5).
 *
 * <p>springdoc introspects the DTOs with Jackson 2, while the application serializes them with
 * Jackson 3 (01-build gotcha 3), so the snake_case strategy of {@code JsonConfiguration} has to be
 * repeated here. The {@code com.fasterxml} annotations are shared by both, so {@code @JsonProperty}
 * and {@code @JsonInclude} read the same either way.
 *
 * <p>Response DTOs ({@code ..web.dto.response..}) list as {@code required} every property that is
 * always serialized: those without an omitting {@code @JsonInclude} (Jblink's non-{@code omitempty}
 * fields, such as {@code transaction.amount} or {@code balance.identity_id}). Request DTOs keep
 * what Bean Validation says.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
final class JblinkModelResolver extends ModelResolver {

  private static final String RESPONSE_PACKAGE = "com.jblink.ledger.web.dto.response";

  private static final Set<JsonInclude.Include> OMITTING =
      Set.of(
          JsonInclude.Include.NON_NULL,
          JsonInclude.Include.NON_ABSENT,
          JsonInclude.Include.NON_EMPTY,
          JsonInclude.Include.NON_DEFAULT,
          JsonInclude.Include.CUSTOM);

  JblinkModelResolver() {
    super(snakeCase());
  }

  private static ObjectMapper snakeCase() {
    return Json31.mapper().copy().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
  }

  @Override
  public @Nullable Schema resolve(
      AnnotatedType annotatedType, ModelConverterContext context, Iterator<ModelConverter> next) {
    Schema resolved = super.resolve(annotatedType, context, next);
    if (resolved == null) {
      return null;
    }
    JavaType type = _mapper.constructType(annotatedType.getType());
    Class<?> raw = type.getRawClass();
    if (!raw.getPackageName().equals(RESPONSE_PACKAGE) || raw.isEnum() || type.isContainerType()) {
      return resolved;
    }
    Schema model = definition(resolved, context);
    if (model != null && model.getProperties() != null) {
      model.setRequired(alwaysWritten(type, model));
    }
    return resolved;
  }

  private static @Nullable Schema definition(Schema resolved, ModelConverterContext context) {
    String ref = resolved.get$ref();
    if (ref == null) {
      return resolved;
    }
    return context.getDefinedModels().get(ref.substring(ref.lastIndexOf('/') + 1));
  }

  private List<String> alwaysWritten(JavaType type, Schema model) {
    BeanDescription bean = _mapper.getSerializationConfig().introspect(type);
    JsonInclude.Value classLevel = bean.findPropertyInclusion(JsonInclude.Value.empty());
    List<String> required = new ArrayList<>();
    for (BeanPropertyDefinition property : bean.findProperties()) {
      if (!property.couldSerialize() || !model.getProperties().containsKey(property.getName())) {
        continue;
      }
      JsonInclude.Include inclusion =
          classLevel.withOverrides(property.findInclusion()).getValueInclusion();
      if (!OMITTING.contains(inclusion)) {
        required.add(property.getName());
      }
    }
    return required;
  }
}
