package io.mdmbox;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.mdmbox.common.ApiErrorHandler;

/**
 * Проверяет неизвестный /api/** маршрут через реальный Spring MVC dispatcher
 * и обработчик отсутствующего ресурса; наличие контроллера нужно, чтобы
 * поднялся web-контекст.
 */
@WebMvcTest(controllers = ApiNotFoundWebTest.PresentController.class)
@Import(ApiErrorHandler.class)
class ApiNotFoundWebTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void unknownApiRouteReturnsFriendlyRussian404() throws Exception {
        mvc.perform(get("/api/definitely-missing-route"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value(containsString("API-метод не найден")))
                .andExpect(jsonPath("$.message").value(containsString("перезапустите")))
                .andExpect(jsonPath("$.path").value("/api/definitely-missing-route"));
    }

    @RestController
    static class PresentController {
        @GetMapping("/api/present")
        public String present() {
            return "ok";
        }
    }
}
