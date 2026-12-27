package org.booklore.convertor;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Converter
@RequiredArgsConstructor
@Slf4j
public class MoonHighlightChangesConverter implements AttributeConverter<MoonHighlightChanges, String> {

    private final ObjectMapper objectMapper;

    @Override
    public String convertToDatabaseColumn(MoonHighlightChanges changes) {
        return changes == null ? null : objectMapper.writeValueAsString(changes);
    }

    /** One that a later version wrote mustn't keep the rest of the history from being shown. */
    @Override
    public MoonHighlightChanges convertToEntityAttribute(String json) {
        try {
            return json == null ? null : objectMapper.readValue(json, MoonHighlightChanges.class);
        } catch (JacksonException e) {
            log.warn("Moon+ sync: can't read what a sync did with highlights: {}", e.getMessage());
            return null;
        }
    }
}
