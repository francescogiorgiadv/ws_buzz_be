package it.wsbuzz.backend.room.dto;

import java.util.Map;

/**
 * Stato del cronometro (conto alla rovescia) di una stanza, al momento dello
 * snapshot. Il client non usa orari assoluti del server (gli orologi possono
 * essere sfasati): ricalcola il tempo residuo partendo da {@code remainingMs}
 * e dal momento in cui ha ricevuto lo snapshot.
 *
 * @param durationSeconds durata impostata dall'host, in secondi
 * @param remainingMs millisecondi residui al momento dello snapshot (0 = scaduto)
 * @param running se il tempo sta scorrendo (per l'host e per chi non ha ancora confermato)
 * @param visible se l'host lo mostra ai giocatori
 * @param bound "Vincola con il cronometro": se attivo (e {@code visible}) i
 *     giocatori possono rispondere solo mentre il tempo scorre
 * @param stoppedFor tempo residuo congelato (ms) per ogni giocatore che ha gia'
 *     confermato: per lui il cronometro e' fermo a quel valore
 */
public record TimerView(
    int durationSeconds,
    long remainingMs,
    boolean running,
    boolean visible,
    boolean bound,
    Map<String, Long> stoppedFor) {}
