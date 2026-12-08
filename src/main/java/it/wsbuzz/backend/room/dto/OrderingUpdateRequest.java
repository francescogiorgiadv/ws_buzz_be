package it.wsbuzz.backend.room.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Payload WebSocket con cui un giocatore invia la sequenza corrente del
 * riordino (es. ["C", "A"]): viene mandata intera a ogni lettera aggiunta o
 * rimossa.
 */
public record OrderingUpdateRequest(
    @NotBlank String playerId,
    @NotNull @Size(max = 4) List<@NotBlank @Pattern(regexp = "[ABCD]") String> ordering) {}
