package io.github.todosievnikolay.signalferry.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ApiDocumentationTest {

    private final ApiDocumentation documentation = new ApiDocumentation();

    @Test
    void javadocBecomesMarkdown() {
        assertThat(ApiDocumentation.markdown("""
                 Without <code>rights</code> it may do
                 everything, usually <code>[&quot;SEND&quot;]</code>.

                 <p>The second paragraph.
                """)).isEqualTo("Without `rights` it may do everything, usually `[\"SEND\"]`.\n\nThe second paragraph.");
        assertThat(ApiDocumentation.markdown(null)).isEmpty();
    }

    @Test
    void theFirstSentenceIsTheHeading() {
        assertThat(documentation.getFirstSentence("Send a test. It arrives.")).isEqualTo("Send a test");
        assertThat(documentation.getFirstSentence("Only one.")).isEqualTo("Only one");
        assertThat(documentation.getFirstSentence("Send order.paid now. Then wait.")).isEqualTo("Send order.paid now");
        assertThat(documentation.getFirstSentence("No full stop\n\nMore")).isEqualTo("No full stop");
        assertThat(documentation.getFirstSentence(null)).isEmpty();
    }
}
