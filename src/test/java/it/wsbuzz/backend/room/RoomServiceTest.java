package it.wsbuzz.backend.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import it.wsbuzz.backend.room.dto.RoomJoinedResponse;
import it.wsbuzz.backend.room.dto.RoomView;
import it.wsbuzz.backend.room.dto.TimerRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoomServiceTest {

  private final RoomService roomService = new RoomService();

  @Test
  void createRoom_addsHostAsFirstPlayer() {
    RoomJoinedResponse created = roomService.createRoom("Host");

    assertThat(created.room().players()).hasSize(1);
    assertThat(created.room().players().getFirst().isHost()).isTrue();
    assertThat(created.room().hostId()).isEqualTo(created.playerId());
    assertThat(created.room().locked()).isFalse();
  }

  @Test
  void joinRoom_addsPlayerToExistingRoom() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();

    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");

    assertThat(joined.room().players()).hasSize(2);
    assertThat(joined.room().players()).anyMatch(p -> p.id().equals(joined.playerId()));
  }

  @Test
  void joinRoom_unknownCode_throws() {
    assertThatThrownBy(() -> roomService.joinRoom("ZZZZ", "Player 1"))
        .isInstanceOf(RoomNotFoundException.class);
  }

  @Test
  void buzz_locksRoomAndRejectsSecondBuzz() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");
    RoomJoinedResponse joined2 = roomService.joinRoom(code, "Player 2");

    RoomView afterFirstBuzz = roomService.buzz(code, joined.playerId());
    assertThat(afterFirstBuzz.locked()).isTrue();

    assertThatThrownBy(() -> roomService.buzz(code, joined2.playerId()))
        .isInstanceOf(InvalidRoomOperationException.class);
  }

  @Test
  void buzz_inLeaderboardMode_doesNotLockRoom() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");
    RoomJoinedResponse joined2 = roomService.joinRoom(code, "Player 2");

    roomService.setMode(code, created.playerId(), RoomMode.LEADERBOARD);
    RoomView afterFirstBuzz = roomService.buzz(code, joined.playerId());
    assertThat(afterFirstBuzz.locked()).isFalse();

    RoomView afterSecondBuzz = roomService.buzz(code, joined2.playerId());
    assertThat(afterSecondBuzz.players()).allMatch(p -> p.isHost() || p.buzzedAt() != null);
  }

  @Test
  void setMode_byNonHost_throws() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");

    assertThatThrownBy(() -> roomService.setMode(code, joined.playerId(), RoomMode.LEADERBOARD))
        .isInstanceOf(InvalidRoomOperationException.class);
  }

  @Test
  void adjustScore_incrementsAndDecrementsAndSurvivesUnlock() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");

    roomService.adjustScore(code, created.playerId(), joined.playerId(), 1);
    roomService.adjustScore(code, created.playerId(), joined.playerId(), 1);
    roomService.adjustScore(code, created.playerId(), joined.playerId(), -1);
    RoomView afterUnlock = roomService.unlockBuzz(code, created.playerId(), null);

    assertThat(afterUnlock.players())
        .filteredOn(p -> p.id().equals(joined.playerId()))
        .singleElement()
        .satisfies(p -> assertThat(p.score()).isEqualTo(1));
  }

  @Test
  void adjustScore_byNonHostOrOnHostOrInvalidDelta_throws() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");

    assertThatThrownBy(
            () -> roomService.adjustScore(code, joined.playerId(), joined.playerId(), 1))
        .isInstanceOf(InvalidRoomOperationException.class);
    assertThatThrownBy(
            () -> roomService.adjustScore(code, created.playerId(), created.playerId(), 1))
        .isInstanceOf(InvalidRoomOperationException.class);
    assertThatThrownBy(
            () -> roomService.adjustScore(code, created.playerId(), joined.playerId(), 5))
        .isInstanceOf(InvalidRoomOperationException.class);
  }

  @Test
  void resetScores_setsEveryScoreToZero_andIsHostOnly() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse p1 = roomService.joinRoom(code, "Player 1");
    RoomJoinedResponse p2 = roomService.joinRoom(code, "Player 2");
    roomService.adjustScore(code, created.playerId(), p1.playerId(), 1);
    roomService.adjustScore(code, created.playerId(), p2.playerId(), -1);

    assertThatThrownBy(() -> roomService.resetScores(code, p1.playerId()))
        .isInstanceOf(InvalidRoomOperationException.class);
    RoomView result = roomService.resetScores(code, created.playerId());

    assertThat(result.players()).allSatisfy(p -> assertThat(p.score()).isZero());
  }

  @Test
  void binaryChoice_acceptsOnlyAOrB_andTrueFalseIsHostOnly() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse p1 = roomService.joinRoom(code, "Player 1");
    RoomJoinedResponse p2 = roomService.joinRoom(code, "Player 2");
    roomService.setMode(code, created.playerId(), RoomMode.BINARY_CHOICE);

    assertThatThrownBy(() -> roomService.selectChoice(code, p1.playerId(), "C"))
        .isInstanceOf(InvalidRoomOperationException.class);
    roomService.selectChoice(code, p2.playerId(), "B");
    assertThatThrownBy(() -> roomService.setTrueFalse(code, p1.playerId(), true))
        .isInstanceOf(InvalidRoomOperationException.class);
    RoomView result = roomService.setTrueFalse(code, created.playerId(), true);

    assertThat(result.trueFalse()).isTrue();
    assertThat(result.players())
        .filteredOn(p -> p.id().equals(p2.playerId()))
        .singleElement()
        .satisfies(p -> assertThat(p.choice()).isEqualTo("B"));
  }

  @Test
  void setMode_toDifferentMode_clearsChoices() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");
    roomService.setMode(code, created.playerId(), RoomMode.MULTIPLE_CHOICE);
    roomService.selectChoice(code, joined.playerId(), "D");

    RoomView result = roomService.setMode(code, created.playerId(), RoomMode.BINARY_CHOICE);

    assertThat(result.players()).allSatisfy(p -> assertThat(p.choice()).isNull());
  }

  @Test
  void ordering_updatesLive_confirmsOnlyWhenComplete_andHostCanUnlock() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    RoomJoinedResponse joined = roomService.joinRoom(code, "Player 1");
    String id = joined.playerId();
    roomService.setMode(code, created.playerId(), RoomMode.ORDERING);

    roomService.updateOrdering(code, id, List.of("C", "A"));
    assertThatThrownBy(() -> roomService.confirmOrdering(code, id))
        .isInstanceOf(InvalidRoomOperationException.class);
    assertThatThrownBy(() -> roomService.updateOrdering(code, id, List.of("C", "C")))
        .isInstanceOf(InvalidRoomOperationException.class);
    roomService.updateOrdering(code, id, List.of("C", "A", "D", "B"));
    RoomView confirmed = roomService.confirmOrdering(code, id);

    assertThat(confirmed.players())
        .filteredOn(p -> p.id().equals(id))
        .singleElement()
        .satisfies(
            p -> {
              assertThat(p.ordering()).containsExactly("C", "A", "D", "B");
              assertThat(p.orderingConfirmed()).isTrue();
            });
    assertThatThrownBy(() -> roomService.updateOrdering(code, id, List.of("A")))
        .isInstanceOf(InvalidRoomOperationException.class);
    assertThatThrownBy(() -> roomService.unlockOrdering(code, id, id))
        .isInstanceOf(InvalidRoomOperationException.class);

    RoomView unlocked = roomService.unlockOrdering(code, created.playerId(), null);
    assertThat(unlocked.players())
        .allSatisfy(
            p -> {
              assertThat(p.ordering()).isEmpty();
              assertThat(p.orderingConfirmed()).isFalse();
            });
  }

  @Test
  void timer_startStopResumeReset() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    String host = created.playerId();
    String player = roomService.joinRoom(code, "Player 1").playerId();

    assertThat(created.room().timer().running()).isFalse();

    RoomView started = roomService.controlTimer(code, host, TimerRequest.Action.START, 60);
    assertThat(started.timer().running()).isTrue();
    assertThat(started.timer().durationSeconds()).isEqualTo(60);
    assertThat(started.timer().remainingMs()).isBetween(59_000L, 60_000L);

    RoomView stopped = roomService.controlTimer(code, host, TimerRequest.Action.STOP, null);
    assertThat(stopped.timer().running()).isFalse();
    long frozen = stopped.timer().remainingMs();

    // Ripresa da pausa: la durata scritta nell'input viene ignorata.
    RoomView resumed = roomService.controlTimer(code, host, TimerRequest.Action.START, 10);
    assertThat(resumed.timer().running()).isTrue();
    assertThat(resumed.timer().durationSeconds()).isEqualTo(60);
    assertThat(resumed.timer().remainingMs()).isLessThanOrEqualTo(frozen);

    RoomView reset = roomService.controlTimer(code, host, TimerRequest.Action.RESET, 15);
    assertThat(reset.timer().running()).isFalse();
    assertThat(reset.timer().durationSeconds()).isEqualTo(15);
    assertThat(reset.timer().remainingMs()).isEqualTo(15_000L);

    assertThatThrownBy(
            () -> roomService.controlTimer(code, player, TimerRequest.Action.START, 10))
        .isInstanceOf(InvalidRoomOperationException.class);
    assertThatThrownBy(() -> roomService.controlTimer(code, host, TimerRequest.Action.START, 0))
        .isInstanceOf(InvalidRoomOperationException.class);

    assertThat(reset.timer().visible()).isFalse();
    assertThat(roomService.controlTimer(code, host, TimerRequest.Action.SHOW, null).timer().visible())
        .isTrue();
    assertThat(roomService.controlTimer(code, host, TimerRequest.Action.HIDE, null).timer().visible())
        .isFalse();
  }

  @Test
  void timer_stopsPerPlayerOnConfirm_andForHostWhenAllConfirmed() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    String host = created.playerId();
    String p1 = roomService.joinRoom(code, "Player 1").playerId();
    String p2 = roomService.joinRoom(code, "Player 2").playerId();
    roomService.setMode(code, host, RoomMode.MULTIPLE_CHOICE);
    roomService.controlTimer(code, host, TimerRequest.Action.START, 60);

    RoomView afterFirst = roomService.selectChoice(code, p1, "A");
    assertThat(afterFirst.timer().running()).isTrue();
    assertThat(afterFirst.timer().stoppedFor()).containsOnlyKeys(p1);

    // Sbloccato: il cronometro torna a scorrere anche per lui.
    RoomView unlocked = roomService.unlockChoice(code, host, p1);
    assertThat(unlocked.timer().stoppedFor()).isEmpty();
    roomService.selectChoice(code, p1, "B");

    RoomView afterAll = roomService.selectChoice(code, p2, "C");
    assertThat(afterAll.timer().running()).isFalse();
    assertThat(afterAll.timer().stoppedFor()).containsOnlyKeys(p1, p2);

    RoomView reset = roomService.controlTimer(code, host, TimerRequest.Action.RESET, 60);
    assertThat(reset.timer().stoppedFor()).isEmpty();
  }

  @Test
  void timer_fastestBuzz_stopsForEveryone() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    String host = created.playerId();
    String p1 = roomService.joinRoom(code, "Player 1").playerId();
    roomService.joinRoom(code, "Player 2");
    roomService.controlTimer(code, host, TimerRequest.Action.START, 60);

    RoomView buzzed = roomService.buzz(code, p1);

    assertThat(buzzed.timer().running()).isFalse();
    assertThat(buzzed.timer().stoppedFor()).isEmpty();
  }

  @Test
  void timer_leaderboardBuzz_stopsOnlyForThatPlayer() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    String host = created.playerId();
    String p1 = roomService.joinRoom(code, "Player 1").playerId();
    roomService.joinRoom(code, "Player 2");
    roomService.setMode(code, host, RoomMode.LEADERBOARD);
    roomService.controlTimer(code, host, TimerRequest.Action.START, 60);

    RoomView buzzed = roomService.buzz(code, p1);

    assertThat(buzzed.timer().running()).isTrue();
    assertThat(buzzed.timer().stoppedFor()).containsOnlyKeys(p1);
  }

  @Test
  void timer_bound_allowsAnswersOnlyWhileRunning() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    String host = created.playerId();
    String p1 = roomService.joinRoom(code, "Player 1").playerId();
    String p2 = roomService.joinRoom(code, "Player 2").playerId();
    roomService.setMode(code, host, RoomMode.MULTIPLE_CHOICE);

    // Vincolo attivo ma cronometro nascosto: nessun effetto.
    roomService.controlTimer(code, host, TimerRequest.Action.BIND, null);
    roomService.selectChoice(code, p1, "A");
    roomService.unlockChoice(code, host, null);

    RoomView shown = roomService.controlTimer(code, host, TimerRequest.Action.SHOW, null);
    assertThat(shown.timer().bound()).isTrue();
    assertThatThrownBy(() -> roomService.selectChoice(code, p1, "A"))
        .isInstanceOf(InvalidRoomOperationException.class);

    roomService.controlTimer(code, host, TimerRequest.Action.START, 60);
    roomService.selectChoice(code, p1, "A");

    roomService.controlTimer(code, host, TimerRequest.Action.STOP, null);
    assertThatThrownBy(() -> roomService.selectChoice(code, p2, "B"))
        .isInstanceOf(InvalidRoomOperationException.class);

    roomService.controlTimer(code, host, TimerRequest.Action.UNBIND, null);
    roomService.selectChoice(code, p2, "B");
  }

  @Test
  void unlockBuzz_singleInLeaderboard_allInFastestReopensBuzzer() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();
    String host = created.playerId();
    String p1 = roomService.joinRoom(code, "Player 1").playerId();
    String p2 = roomService.joinRoom(code, "Player 2").playerId();

    roomService.setMode(code, host, RoomMode.LEADERBOARD);
    roomService.buzz(code, p1);
    roomService.buzz(code, p2);
    RoomView single = roomService.unlockBuzz(code, host, p1);
    assertThat(single.players())
        .filteredOn(p -> p.id().equals(p1))
        .singleElement()
        .satisfies(p -> assertThat(p.buzzedAt()).isNull());
    assertThat(single.players())
        .filteredOn(p -> p.id().equals(p2))
        .singleElement()
        .satisfies(p -> assertThat(p.buzzedAt()).isNotNull());
    assertThatThrownBy(() -> roomService.unlockBuzz(code, p1, null))
        .isInstanceOf(InvalidRoomOperationException.class);

    roomService.setMode(code, host, RoomMode.FASTEST);
    roomService.unlockBuzz(code, host, null);
    assertThat(roomService.buzz(code, p1).locked()).isTrue();
    RoomView all = roomService.unlockBuzz(code, host, null);
    assertThat(all.locked()).isFalse();
    assertThat(all.players()).allSatisfy(p -> assertThat(p.buzzedAt()).isNull());
  }

  @Test
  void leaveRoom_hostLeaving_closesRoom() {
    RoomJoinedResponse created = roomService.createRoom("Host");
    String code = created.room().code();

    RoomView result = roomService.leaveRoom(code, created.playerId());

    assertThat(result).isNull();
    assertThatThrownBy(() -> roomService.getRoom(code)).isInstanceOf(RoomNotFoundException.class);
  }
}
