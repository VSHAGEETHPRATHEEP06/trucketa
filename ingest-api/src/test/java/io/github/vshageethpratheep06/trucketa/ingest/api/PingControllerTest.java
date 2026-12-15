package io.github.vshageethpratheep06.trucketa.ingest.api;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.vshageethpratheep06.trucketa.ingest.ClockSkewException;
import io.github.vshageethpratheep06.trucketa.ingest.PingPublisher;

@WebMvcTest(PingController.class)
class PingControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    PingPublisher publisher;

    @Test
    void acceptsAValidBatch() throws Exception {
        when(publisher.publish(anyList())).thenReturn(1);

        mvc.perform(post("/v1/pings").contentType(MediaType.APPLICATION_JSON).content(batch(6.9271)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(1));
    }

    @Test
    void rejectsALatitudeOutOfRange() throws Exception {
        mvc.perform(post("/v1/pings").contentType(MediaType.APPLICATION_JSON).content(batch(91.0)))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(publisher);
    }

    @Test
    void rejectsAnEmptyBatch() throws Exception {
        mvc.perform(post("/v1/pings").contentType(MediaType.APPLICATION_JSON).content("{\"pings\":[]}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(publisher);
    }

    @Test
    void reportsClockSkewAsAProblemDetail() throws Exception {
        when(publisher.publish(anyList()))
                .thenThrow(new ClockSkewException("p-1", Instant.parse("2030-01-01T00:00:00Z"), Instant.now()));

        mvc.perform(post("/v1/pings").contentType(MediaType.APPLICATION_JSON).content(batch(6.9271)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    private static String batch(double lat) {
        return """
                {"pings":[{"pingId":"p-1","routeId":"R-1","truckId":"T-1",
                           "deviceTime":"2026-12-11T08:00:00Z","lat":%s,"lon":79.8612,"speedMps":11.2}]}
                """.formatted(lat);
    }
}
