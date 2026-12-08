package it.wsbuzz.backend.room;

import it.wsbuzz.backend.room.dto.PlayerView;
import it.wsbuzz.backend.room.dto.RoomView;
import it.wsbuzz.backend.room.dto.TimerView;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Aggregato mutabile che rappresenta lo stato "live" di una stanza: interamente
 * in memoria, nessuna persistenza (vedi nota architetturale in
 * STRUTTURA_PROGETTO.md). Vive dalla creazione fino a quando l'host la chiude
 * o il processo viene riavviato.
 *
 * <p>Tutte le mutazioni passano da metodi {@code synchronized} su questa
 * istanza: il volume di scrittura per singola stanza (join, buzz, reset) e'
 * basso, quindi un lock a grana grossa e' piu' che sufficiente e tiene la
 * logica semplice da leggere.
 */
public class Room {

  private static final int MAX_DEFINITION_LENGTH = 1000;
  private static final Set<String> VALID_CHOICES = Set.of("A", "B", "C", "D");
  private static final Set<String> VALID_BINARY_CHOICES = Set.of("A", "B");

  private final String code;
  private final long createdAt;
  private final Map<String, PlayerView> players = new LinkedHashMap<>();
  private String hostId;
  private boolean locked;
  private RoomMode mode = RoomMode.FASTEST;
  private boolean trueFalse;

  /** Durata massima del cronometro: 99:59, cosi' resta leggibile come mm:ss. */
  public static final int MAX_TIMER_SECONDS = 5999;
  private static final int DEFAULT_TIMER_SECONDS = 30;

  // Cronometro (conto alla rovescia): quando scorre conta timerEndsAt, quando
  // e' fermo il tempo residuo e' congelato in timerRemainingMs.
  private int timerDurationSeconds = DEFAULT_TIMER_SECONDS;
  private long timerRemainingMs = DEFAULT_TIMER_SECONDS * 1000L;
  private Long timerEndsAt;
  // Nascosto ai giocatori finche' l'host non lo mostra.
  private boolean timerVisible;
  // "Vincola con il cronometro": i giocatori possono rispondere solo mentre il
  // tempo scorre. Vale solo se il cronometro e' visibile ai giocatori.
  private boolean timerBound;
  // Tempo residuo congelato per ogni giocatore che ha gia' confermato la sua
  // risposta: per lui il cronometro e' fermo, per gli altri continua.
  private final Map<String, Long> timerStoppedFor = new HashMap<>();

  public Room(String code) {
    this.code = code;
    this.createdAt = System.currentTimeMillis();
  }

  public synchronized PlayerView addHost(String name) {
    PlayerView host =
        new PlayerView(
            newPlayerId(), name, true, System.currentTimeMillis(), null, "", false, null, 0, List.of(), false);
    this.hostId = host.id();
    players.put(host.id(), host);
    return host;
  }

  public synchronized PlayerView addPlayer(String name) {
    PlayerView player =
        new PlayerView(
            newPlayerId(), name, false, System.currentTimeMillis(), null, "", false, null, 0, List.of(), false);
    players.put(player.id(), player);
    return player;
  }

  public synchronized void removePlayer(String playerId) {
    players.remove(playerId);
    timerStoppedFor.remove(playerId);
    // Se usciva l'ultimo che non aveva ancora confermato, il tempo si ferma.
    stopTimerIfAllConfirmed();
  }

  /**
   * Registra il buzz di un giocatore. In modalita' {@link RoomMode#FASTEST} il
   * primo buzz valido blocca il buzzer per tutti (fino al prossimo
   * {@link #unlockAllBuzzes()} da parte dell'host); in {@link RoomMode#LEADERBOARD}
   * il buzzer resta aperto cosi' ogni giocatore puo' prenotarsi e formare una
   * classifica.
   */
  public synchronized void buzz(String playerId) {
    PlayerView player = requirePlayer(playerId);
    if (locked) {
      throw new InvalidRoomOperationException("Il buzzer e' bloccato, attendi il prossimo round");
    }
    if (player.buzzedAt() != null) {
      throw new InvalidRoomOperationException("Hai gia' prenotato in questo round");
    }
    requireTimerOpen();
    players.put(playerId, withBuzz(player, System.currentTimeMillis()));
    if (mode == RoomMode.FASTEST) {
      locked = true;
      // Buzzer a esclusione: la prenotazione ferma il cronometro per tutti.
      stopTimer();
    } else {
      onPlayerConfirmed(playerId);
    }
  }


  /**
   * Annulla la prenotazione di un singolo giocatore (classifica), che puo'
   * cosi' prenotarsi di nuovo.
   */
  public synchronized void unlockBuzz(String playerId) {
    PlayerView player = requirePlayer(playerId);
    players.put(playerId, withBuzz(player, null));
    pruneTimerStops();
  }

  /**
   * Annulla le prenotazioni di tutti. Nel buzzer a esclusione riapre anche il
   * buzzer, che si era bloccato al primo buzz.
   */
  public synchronized void unlockAllBuzzes() {
    players.replaceAll((id, player) -> withBuzz(player, null));
    if (mode == RoomMode.FASTEST) {
      locked = false;
    }
    pruneTimerStops();
  }

  /** Lock/unlock manuale da parte dell'host, indipendente da un buzz. */
  public synchronized void setLocked(boolean locked) {
    this.locked = locked;
  }

  /**
   * Cambia la modalita' di gioco della stanza. Effetto solo sui prossimi buzz.
   * Se la modalita' cambia davvero le scelte gia' fatte vengono azzerate, cosi'
   * una risposta C/D della scelta multipla non resta appesa in scelta binaria;
   * lo stesso vale per le sequenze del riordino.
   */
  public synchronized void setMode(RoomMode mode) {
    if (this.mode != mode) {
      players.replaceAll((id, player) -> withOrdering(withChoice(player, null), List.of(), false));
    }
    this.mode = mode;
    // Cosa conta come "confermato" dipende dalla modalita'.
    pruneTimerStops();
  }

  /** In scelta binaria mostra le due risposte come Vero/Falso invece che A/B. */
  public synchronized void setTrueFalse(boolean trueFalse) {
    this.trueFalse = trueFalse;
  }

  /**
   * Aggiorna in tempo reale il testo della definizione mentre il giocatore
   * scrive (broadcastato subito, cosi' l'host vede le modifiche live). Non
   * consentito dopo la conferma.
   */
  public synchronized void updateDefinition(String playerId, String text) {
    PlayerView player = requirePlayer(playerId);
    if (player.definitionConfirmed()) {
      throw new InvalidRoomOperationException("La definizione e' gia' stata confermata");
    }
    requireTimerOpen();
    String value = text == null ? "" : text;
    if (value.length() > MAX_DEFINITION_LENGTH) {
      throw new InvalidRoomOperationException(
          "La definizione supera i " + MAX_DEFINITION_LENGTH + " caratteri");
    }
    players.put(playerId, withDefinition(player, value, false));
  }

  /**
   * Conferma la definizione corrente di un giocatore: da quel momento il
   * testo non e' piu' modificabile finche' l'host non sblocca l'area con
   * {@link #unlockDefinition(String)} o {@link #unlockAllDefinitions()}.
   */
  public synchronized void confirmDefinition(String playerId) {
    PlayerView player = requirePlayer(playerId);
    if (player.definitionConfirmed()) {
      throw new InvalidRoomOperationException("La definizione e' gia' stata confermata");
    }
    requireTimerOpen();
    players.put(playerId, withDefinition(player, player.definition(), true));
    onPlayerConfirmed(playerId);
  }

  /** Sblocca l'area definizione di un singolo giocatore, azzerando il testo. */
  public synchronized void unlockDefinition(String playerId) {
    PlayerView player = requirePlayer(playerId);
    players.put(playerId, withDefinition(player, "", false));
    pruneTimerStops();
  }

  /** Sblocca l'area definizione di tutti i giocatori, azzerando i testi. */
  public synchronized void unlockAllDefinitions() {
    players.replaceAll((id, player) -> withDefinition(player, "", false));
    pruneTimerStops();
  }

  /**
   * Registra la risposta scelta da un giocatore tra A/B/C/D. Una volta scelta
   * non e' piu' modificabile finche' l'host non la sblocca.
   */
  public synchronized void selectChoice(String playerId, String choice) {
    PlayerView player = requirePlayer(playerId);
    if (player.choice() != null) {
      throw new InvalidRoomOperationException("Hai gia' scelto una risposta in questo round");
    }
    requireTimerOpen();
    Set<String> valid = mode == RoomMode.BINARY_CHOICE ? VALID_BINARY_CHOICES : VALID_CHOICES;
    if (!valid.contains(choice)) {
      throw new InvalidRoomOperationException("Risposta non valida");
    }
    players.put(playerId, withChoice(player, choice));
    onPlayerConfirmed(playerId);
  }

  /** Sblocca la scelta di un singolo giocatore, permettendogli di rispondere di nuovo. */
  public synchronized void unlockChoice(String playerId) {
    PlayerView player = requirePlayer(playerId);
    players.put(playerId, withChoice(player, null));
    pruneTimerStops();
  }

  /** Sblocca la scelta di tutti i giocatori. */
  public synchronized void unlockAllChoices() {
    players.replaceAll((id, player) -> withChoice(player, null));
    pruneTimerStops();
  }

  /**
   * Aggiorna in tempo reale la sequenza del riordino di un giocatore: il
   * client invia l'intera sequenza corrente a ogni lettera aggiunta o rimossa,
   * cosi' l'host la vede live. Le lettere devono essere tra A/B/C/D e senza
   * ripetizioni. Non consentito dopo la conferma.
   */
  public synchronized void updateOrdering(String playerId, List<String> ordering) {
    PlayerView player = requirePlayer(playerId);
    if (player.orderingConfirmed()) {
      throw new InvalidRoomOperationException("L'ordine e' gia' stato confermato");
    }
    requireTimerOpen();
    List<String> value = ordering == null ? List.of() : List.copyOf(ordering);
    if (value.size() > VALID_CHOICES.size()
        || !VALID_CHOICES.containsAll(value)
        || new HashSet<>(value).size() != value.size()) {
      throw new InvalidRoomOperationException("Ordine non valido");
    }
    players.put(playerId, withOrdering(player, value, false));
  }

  /**
   * Conferma la sequenza del riordino: serve che tutte e quattro le lettere
   * siano state inserite. Da quel momento non e' piu' modificabile finche'
   * l'host non la sblocca o avvia un nuovo round.
   */
  public synchronized void confirmOrdering(String playerId) {
    PlayerView player = requirePlayer(playerId);
    if (player.orderingConfirmed()) {
      throw new InvalidRoomOperationException("L'ordine e' gia' stato confermato");
    }
    if (player.ordering().size() != VALID_CHOICES.size()) {
      throw new InvalidRoomOperationException("Inserisci tutte le lettere prima di confermare");
    }
    requireTimerOpen();
    players.put(playerId, withOrdering(player, player.ordering(), true));
    onPlayerConfirmed(playerId);
  }

  /** Sblocca il riordino di un singolo giocatore, azzerando la sequenza. */
  public synchronized void unlockOrdering(String playerId) {
    PlayerView player = requirePlayer(playerId);
    players.put(playerId, withOrdering(player, List.of(), false));
    pruneTimerStops();
  }

  /** Sblocca il riordino di tutti i giocatori, azzerando le sequenze. */
  public synchronized void unlockAllOrderings() {
    players.replaceAll((id, player) -> withOrdering(player, List.of(), false));
    pruneTimerStops();
  }

  /**
   * Modifica il punteggio di un concorrente di {@code delta} punti. Il
   * punteggio sopravvive ai nuovi round e ai cambi di modalita'. L'host non
   * ha punteggio.
   */
  public synchronized void adjustScore(String playerId, int delta) {
    PlayerView player = requirePlayer(playerId);
    if (player.isHost()) {
      throw new InvalidRoomOperationException("L'host non ha un punteggio");
    }
    players.put(playerId, withScore(player, player.score() + delta));
  }

  /** Riporta a zero il punteggio di tutti i concorrenti. */
  public synchronized void resetScores() {
    players.replaceAll((id, player) -> withScore(player, 0));
  }

  /**
   * Avvia il cronometro. Se era in pausa a meta' riprende dal tempo residuo;
   * altrimenti (appena resettato o scaduto) parte un nuovo conto alla rovescia
   * di {@code durationSeconds}: in quel caso i giocatori che hanno gia'
   * confermato restano fermi al tempo pieno, gli altri vedono il tempo scorrere.
   */
  public synchronized void startTimer(int durationSeconds) {
    long now = System.currentTimeMillis();
    long remaining = timerRemaining(now);
    if (timerEndsAt != null && remaining > 0) {
      return; // gia' in corso
    }
    timerEndsAt = null;
    timerRemainingMs = remaining;
    boolean paused = remaining > 0 && remaining < timerDurationSeconds * 1000L;
    if (!paused) {
      setTimerDuration(durationSeconds);
      timerStoppedFor.clear();
    }
    // Nel buzzer a esclusione non ci sono stop personali: il tempo e' uno per tutti.
    for (PlayerView p : players.values()) {
      if (mode != RoomMode.FASTEST && !p.isHost() && hasConfirmed(p)) {
        timerStoppedFor.putIfAbsent(p.id(), timerRemainingMs);
      }
    }
    timerEndsAt = now + timerRemainingMs;
  }

  /** Ferma il cronometro congelando il tempo residuo. */
  public synchronized void stopTimer() {
    timerRemainingMs = timerRemaining(System.currentTimeMillis());
    timerEndsAt = null;
  }

  /** Ferma il cronometro e lo riporta a {@code durationSeconds}. */
  public synchronized void resetTimer(int durationSeconds) {
    setTimerDuration(durationSeconds);
    timerEndsAt = null;
    timerStoppedFor.clear();
  }

  /** Mostra o nasconde il cronometro ai giocatori (l'host lo vede sempre). */
  public synchronized void setTimerVisible(boolean visible) {
    this.timerVisible = visible;
  }

  /**
   * Vincola le risposte dei giocatori al cronometro: se attivo (e il
   * cronometro e' visibile) si puo' rispondere solo mentre il tempo scorre.
   */
  public synchronized void setTimerBound(boolean bound) {
    this.timerBound = bound;
  }

  /** Rifiuta l'azione di un giocatore se e' vincolata al cronometro e il tempo non scorre. */
  private void requireTimerOpen() {
    if (!timerVisible || !timerBound) {
      return;
    }
    long remaining = timerRemaining(System.currentTimeMillis());
    if (timerEndsAt != null && remaining > 0) {
      return;
    }
    throw new InvalidRoomOperationException(
        timerStarted() && remaining == 0
            ? "Tempo scaduto"
            : "Attendi che l'host avvii il cronometro");
  }

  private void setTimerDuration(int durationSeconds) {
    if (durationSeconds < 1 || durationSeconds > MAX_TIMER_SECONDS) {
      throw new InvalidRoomOperationException(
          "La durata deve essere tra 1 e " + MAX_TIMER_SECONDS + " secondi");
    }
    timerDurationSeconds = durationSeconds;
    timerRemainingMs = durationSeconds * 1000L;
  }

  private long timerRemaining(long now) {
    return timerEndsAt == null ? timerRemainingMs : Math.max(0, timerEndsAt - now);
  }

  /** Il cronometro e' stato avviato (sta scorrendo, e' in pausa o e' scaduto). */
  private boolean timerStarted() {
    return timerEndsAt != null || timerRemainingMs < timerDurationSeconds * 1000L;
  }

  /**
   * Un giocatore ha confermato la sua risposta: il suo cronometro si ferma al
   * tempo residuo attuale. Quando hanno confermato tutti, si ferma anche per
   * l'host.
   */
  private void onPlayerConfirmed(String playerId) {
    if (!timerStarted()) {
      return; // se l'host avvia dopo, startTimer lo tiene gia' fermo
    }
    timerStoppedFor.putIfAbsent(playerId, timerRemaining(System.currentTimeMillis()));
    stopTimerIfAllConfirmed();
  }

  private void stopTimerIfAllConfirmed() {
    if (timerEndsAt == null) {
      return;
    }
    List<PlayerView> competitors = players.values().stream().filter(p -> !p.isHost()).toList();
    if (!competitors.isEmpty() && competitors.stream().allMatch(this::hasConfirmed)) {
      stopTimer();
    }
  }

  /** Toglie lo stop personale a chi non risulta piu' confermato (sblocco, nuovo round...). */
  private void pruneTimerStops() {
    timerStoppedFor.keySet().removeIf(id -> !hasConfirmed(players.get(id)));
  }

  /** Se il giocatore ha gia' dato la sua risposta, secondo la modalita' corrente. */
  private boolean hasConfirmed(PlayerView p) {
    if (p == null) {
      return false;
    }
    return switch (mode) {
      case FASTEST, LEADERBOARD -> p.buzzedAt() != null;
      case DEFINITIONS -> p.definitionConfirmed();
      case MULTIPLE_CHOICE, BINARY_CHOICE -> p.choice() != null;
      case ORDERING -> p.orderingConfirmed();
    };
  }

  public synchronized boolean isHost(String playerId) {
    return hostId != null && hostId.equals(playerId);
  }

  public synchronized boolean isEmpty() {
    return players.isEmpty();
  }

  public synchronized RoomView snapshot() {
    long remaining = timerRemaining(System.currentTimeMillis());
    TimerView timer =
        new TimerView(
            timerDurationSeconds,
            remaining,
            timerEndsAt != null && remaining > 0,
            timerVisible,
            timerBound,
            Map.copyOf(timerStoppedFor));
    return new RoomView(
        code, hostId, createdAt, locked, mode, trueFalse, timer, List.copyOf(players.values()));
  }

  private PlayerView requirePlayer(String playerId) {
    PlayerView player = players.get(playerId);
    if (player == null) {
      throw new InvalidRoomOperationException("Giocatore non presente nella stanza");
    }
    return player;
  }

  private static PlayerView withBuzz(PlayerView p, Long buzzedAt) {
    return new PlayerView(
        p.id(), p.name(), p.isHost(), p.joinedAt(), buzzedAt, p.definition(),
        p.definitionConfirmed(), p.choice(), p.score(), p.ordering(), p.orderingConfirmed());
  }

  private static PlayerView withDefinition(PlayerView p, String definition, boolean confirmed) {
    return new PlayerView(
        p.id(), p.name(), p.isHost(), p.joinedAt(), p.buzzedAt(), definition,
        confirmed, p.choice(), p.score(), p.ordering(), p.orderingConfirmed());
  }

  private static PlayerView withChoice(PlayerView p, String choice) {
    return new PlayerView(
        p.id(), p.name(), p.isHost(), p.joinedAt(), p.buzzedAt(), p.definition(),
        p.definitionConfirmed(), choice, p.score(), p.ordering(), p.orderingConfirmed());
  }

  private static PlayerView withScore(PlayerView p, int score) {
    return new PlayerView(
        p.id(), p.name(), p.isHost(), p.joinedAt(), p.buzzedAt(), p.definition(),
        p.definitionConfirmed(), p.choice(), score, p.ordering(), p.orderingConfirmed());
  }

  private static PlayerView withOrdering(PlayerView p, List<String> ordering, boolean confirmed) {
    return new PlayerView(
        p.id(), p.name(), p.isHost(), p.joinedAt(), p.buzzedAt(), p.definition(),
        p.definitionConfirmed(), p.choice(), p.score(), ordering, confirmed);
  }

  private static String newPlayerId() {
    return UUID.randomUUID().toString();
  }
}
