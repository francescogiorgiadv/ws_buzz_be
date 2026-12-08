package it.wsbuzz.backend.room.dto;

import java.util.List;

/**
 * Snapshot immutabile di un giocatore, esposto via REST/WebSocket.
 * Rispecchia 1:1 {@code Player} lato frontend (player.model.ts).
 */
public record PlayerView(
    String id,
    String name,
    boolean isHost,
    long joinedAt,
    Long buzzedAt,
    String definition,
    boolean definitionConfirmed,
    String choice,
    int score,
    List<String> ordering,
    boolean orderingConfirmed) {}
