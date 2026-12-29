package ami.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

// Contrato HTTP de la API (codigos y cuerpos), con la capa ICE reemplazada por el doble de GestorSesionesTest.
class ApiControladorTest {

    private GestorSesiones gestor;
    private MockMvc mvc;

    @BeforeEach
    void preparar() {
        gestor = new GestorSesiones(m -> new GestorSesionesTest.ServiciosFalsos(), "registro", 0, 30);
        mvc = MockMvcBuilders.standaloneSetup(new ApiControlador(gestor, null))
                .setControllerAdvice(new ManejadorErrores()).build();
    }

    @AfterEach
    void apagar() {
        gestor.apagar();
    }

    private String login(String usuario) throws Exception {
        String cuerpo = mvc.perform(post("/api/sesion").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usuario\":\"" + usuario + "\",\"clave\":\"" + usuario + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usuario").value(usuario))
                .andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(cuerpo).get("token").asText();
    }

    @Test
    void loginMaloDa403() throws Exception {
        mvc.perform(post("/api/sesion").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usuario\":\"op\",\"clave\":\"x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.mensaje").value("credenciales invalidas"));
    }

    @Test
    void sinTokenDa401() throws Exception {
        mvc.perform(get("/api/estado")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/estado").header("Authorization", "Bearer inventado")).andExpect(status().isUnauthorized());
    }

    @Test
    void estadoYTransformadoresConToken() throws Exception {
        String t = login("op");
        mvc.perform(get("/api/estado").header("Authorization", "Bearer " + t))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transformadores").value(2))
                .andExpect(jsonPath("$.contadores.Normal").value(1))
                .andExpect(jsonPath("$.circuitos[0].circuitId").value("C-1"));
        mvc.perform(get("/api/transformadores").param("filtro", "T-2").header("Authorization", "Bearer " + t))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].estado").value("Alerta"));
    }

    @Test
    void operadorRecibe403EnAnalitica() throws Exception {
        String t = login("op");
        mvc.perform(post("/api/analitica").header("Authorization", "Bearer " + t)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mesDesde\":1,\"mesHasta\":12,\"trabajadores\":0}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void analistaLanzaBalanceYCuerpoMaloDa400() throws Exception {
        String t = login("an");
        mvc.perform(post("/api/analitica").header("Authorization", "Bearer " + t)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mesDesde\":1,\"mesHasta\":3,\"trabajadores\":2}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.estado").value("EN_CURSO"));
        mvc.perform(post("/api/analitica").header("Authorization", "Bearer " + t)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mesDesde\":4,\"mesHasta\":3,\"trabajadores\":2}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/analitica").header("Authorization", "Bearer " + t)
                        .contentType(MediaType.APPLICATION_JSON).content("no es json"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/analitica/noexiste").header("Authorization", "Bearer " + t))
                .andExpect(status().isNotFound());
    }

    @Test
    void cerrarSesionInvalidaElToken() throws Exception {
        String t = login("op");
        mvc.perform(delete("/api/sesion").header("Authorization", "Bearer " + t)).andExpect(status().isNoContent());
        mvc.perform(get("/api/sesion").header("Authorization", "Bearer " + t)).andExpect(status().isUnauthorized());
    }
}
