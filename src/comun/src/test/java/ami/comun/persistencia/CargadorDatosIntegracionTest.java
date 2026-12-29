package ami.comun.persistencia;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Integracion: carga un dataset diminuto escrito en una carpeta temporal. Se omite sin variables de entorno. */
class CargadorDatosIntegracionTest {

    @TempDir
    Path carpeta;

    private ConexionBD bd;

    /** Deja la base como estaba (solo borra filas TST-...). */
    @AfterEach
    void limpiar() throws Exception {
        if (bd != null) {
            BdPrueba.limpiarPrueba(bd);
        }
    }

    private void escribir(String nombre, String contenido) throws Exception {
        Files.write(carpeta.resolve(nombre), contenido.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void cargaTopologiaYReferenciaDosVeces() throws Exception {
        bd = BdPrueba.conexionOOmitir();
        BdPrueba.crearEsquema(bd);
        BdPrueba.limpiarPrueba(bd);                  // estado conocido, sin depender de otras pruebas

        escribir("circuitos.csv",
                "circuit_id,nombre,subestacion_id,zona,tension_nominal_kv\n"
                + "TST-CD-MT,Circuito CD,TST-CD-SUB,Zona CD,13.2\n");
        escribir("transformadores.csv",
                "transformer_id,circuit_id,macromedidor_id,capacidad_kva,latitud,longitud,barrio\n"
                + "TST-CD-T1,TST-CD-MT,MACRO-TST-CD-T1,75.0,3.46,-76.51,Sector-1\n"
                + "TST-CD-T2,TST-CD-MT,MACRO-TST-CD-T2,75.0,3.47,-76.52,Sector-2\n");
        escribir("medidores.csv",
                "meter_id,transformer_id,tipo_usuario,latitud,longitud,estrato\n"
                + "TST-CD-SM1,TST-CD-T1,Residencial,3.46,-76.51,2\n"
                + "TST-CD-SM2,TST-CD-T1,Comercial,3.46,-76.51,3\n"
                + "TST-CD-SM3,TST-CD-T2,Industrial,3.47,-76.52,4\n");
        escribir("balance_mensual_referencia.csv",
                "mes,nombre_mes,circuit_id,transformer_id,energia_inyectada_kwh,energia_registrada_medidores_kwh,"
                + "perdidas_totales_kwh,porcentaje_perdidas,clasificacion_analitica\n"
                + "1,January,TST-CD-MT,TST-CD-T1,1000.0,960.0,40.0,4.0,NORMAL (Perdidas tecnicas operativas)\n"
                + "1,January,TST-CD-MT,TST-CD-T2,1000.0,800.0,200.0,20.0,ALTO RIESGO (Perdidas no tecnicas / Fraude severo)\n");

        RepositorioJdbc repo = new RepositorioJdbc(bd);
        try {
            CargadorDatos.Conteos primera = CargadorDatos.cargar(carpeta, repo);
            CargadorDatos.Conteos segunda = CargadorDatos.cargar(carpeta, repo); // idempotente
            assertEquals(1, primera.circuitos);
            assertEquals(2, primera.transformadores);
            assertEquals(3, primera.medidores);
            assertEquals(2, primera.referencia);
            assertEquals(primera.toString(), segunda.toString());
        } finally {
            repo.cerrar();
        }

        assertEquals(1, BdPrueba.contar(bd, "SELECT count(*) FROM topologia.circuito WHERE circuit_id = 'TST-CD-MT'"));
        assertEquals(2, BdPrueba.contar(bd, "SELECT count(*) FROM topologia.transformador WHERE circuit_id = 'TST-CD-MT'"));
        assertEquals(3, BdPrueba.contar(bd,
                "SELECT count(*) FROM topologia.medidor WHERE transformer_id IN ('TST-CD-T1', 'TST-CD-T2')"));
        assertEquals(2, BdPrueba.contar(bd, "SELECT count(*) FROM telemetria.balance_referencia WHERE circuit_id = 'TST-CD-MT'"));
    }
}
