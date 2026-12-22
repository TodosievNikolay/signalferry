package io.github.todosievnikolay.signalferry.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class IdsTest {

    @Test
    void idsAreVersion7AndCarryTheCurrentTime() {
        UUID id = Ids.next();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(id.getMostSignificantBits() >>> 16).isCloseTo(System.currentTimeMillis(), org.assertj.core.data.Offset.offset(1000L));
    }

    @Test
    void laterIdsSortLaterEvenWithinOneMillisecond() {
        List<String> ids = IntStream.range(0, 20_000).mapToObj(i -> Ids.next().toString()).toList();

        // the text form sorts like the bytes, and bytes are what PostgreSQL compares
        assertThat(ids).isSorted().doesNotHaveDuplicates();
    }
}
