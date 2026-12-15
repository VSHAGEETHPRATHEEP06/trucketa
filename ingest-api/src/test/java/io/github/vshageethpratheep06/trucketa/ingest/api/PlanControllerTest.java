package io.github.vshageethpratheep06.trucketa.ingest.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.vshageethpratheep06.trucketa.ingest.InvalidPlanException;
import io.github.vshageethpratheep06.trucketa.ingest.PlanPublisher;

@WebMvcTest(PlanController.class)
class PlanControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    PlanPublisher publisher;

    @Test
    void acceptsAValidPlan() throws Exception {
        mvc.perform(post("/v1/route-plans").contentType(MediaType.APPLICATION_JSON).content(plan("""
                        [{"stopId":"S1","sequence":1,"lat":6.93,"lon":79.86,"plannedDwellSeconds":90}]""")))
                .andExpect(status().isAccepted());

        verify(publisher).publish(any(RoutePlanRequest.class));
    }

    @Test
    void rejectsAPlanWithNoStops() throws Exception {
        mvc.perform(post("/v1/route-plans").contentType(MediaType.APPLICATION_JSON).content(plan("[]")))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(publisher);
    }

    @Test
    void reportsAnInconsistentPlanAsAProblemDetail() throws Exception {
        doThrow(new InvalidPlanException("Stop id S1 appears twice")).when(publisher).publish(any());

        mvc.perform(post("/v1/route-plans").contentType(MediaType.APPLICATION_JSON).content(plan("""
                        [{"stopId":"S1","sequence":1,"lat":6.93,"lon":79.86}]""")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Stop id S1 appears twice"));
    }

    private static String plan(String stops) {
        return """
                {"routeId":"R-1","truckId":"T-1","serviceDate":"2026-12-11",
                 "depot":{"lat":6.9271,"lon":79.8612},"plannedSpeedMps":11.1,"stops":%s}
                """.formatted(stops);
    }
}
