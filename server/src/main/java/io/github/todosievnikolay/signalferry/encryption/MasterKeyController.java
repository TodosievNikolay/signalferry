package io.github.todosievnikolay.signalferry.encryption;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Installation")
class MasterKeyController {

    private final MasterKeyRotation rotation;

    MasterKeyController(MasterKeyRotation rotation) {
        this.rotation = rotation;
    }

    /**
     * See which master keys the database needs. Look here while you replace one. The answer contains ids and never the keys.
     * When {@code waiting} is 0 and all nodes have the new settings, nothing needs the other keys any more.
     */
    @GetMapping("/admin/master-keys")
    MasterKeyRotation.Status status() {
        return rotation.status();
    }
}
