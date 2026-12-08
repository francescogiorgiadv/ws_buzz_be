package it.wsbuzz.backend.room.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Payload WebSocket per avviare, fermare o resettare il cronometro della
 * stanza (solo host). {@code durationSeconds} e' il valore scritto dall'host
 * nell'input: usato all'avvio di un conto alla rovescia nuovo e al reset,
 * ignorato quando si riprende un cronometro messo in pausa e da stop/show/hide. Il
 * range viene validato in {@code Room}, cosi' l'host riceve un errore leggibile.
 */
public record TimerRequest(
    @NotBlank String requesterId, @NotNull Action action, Integer durationSeconds) {

  public enum Action {
    START,
    STOP,
    RESET,
    /** Mostra il cronometro ai giocatori. */
    SHOW,
    /** Nasconde il cronometro ai giocatori. */
    HIDE,
    /** Vincola le risposte al cronometro: si risponde solo mentre il tempo scorre. */
    BIND,
    /** Toglie il vincolo: i giocatori rispondono liberamente. */
    UNBIND
  }
}
