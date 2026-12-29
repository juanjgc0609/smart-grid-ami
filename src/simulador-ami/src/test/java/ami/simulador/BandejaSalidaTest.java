package ami.simulador;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import SmartGrid.Lectura;
import SmartGrid.SenalCritica;
import ami.simulador.confiable.BandejaSalida;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** BandejaSalida: guardar, cargar, borrar, archivo corrupto y continuidad del seq tras un reinicio. */
class BandejaSalidaTest {

    private static SenalCritica senal(String corrida, String medidor, long seq) {
        Lectura l = new Lectura(medidor, "T-1", 30_000L * seq, 120.5, 1.25, 10.0, "LAST_GASP", 1_700_000_000_000L + seq);
        return new SenalCritica(corrida + "-" + medidor + "-" + seq, medidor, seq, l);
    }

    @Test
    void guardaCargaYBorra(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        SenalCritica s = senal("c1", "SM-1", 1);
        b.guardar(s, "NORMAL", "REAL");
        assertTrue(Files.isRegularFile(tmp.resolve("c1").resolve("c1-SM-1-1.msg")));

        List<BandejaSalida.Guardada> cargadas = new BandejaSalida(tmp, "c1").cargarTodas();
        assertEquals(1, cargadas.size());
        SenalCritica c = cargadas.get(0).senal();
        assertEquals("NORMAL", cargadas.get(0).codigoOriginal());
        assertEquals("REAL", cargadas.get(0).origen());
        assertEquals("c1-SM-1-1", c.idMensaje);
        assertEquals("SM-1", c.origenId);
        assertEquals(1, c.seq);
        assertEquals("LAST_GASP", c.lectura.codigoEvento);
        assertEquals(s.lectura.tsEmision, c.lectura.tsEmision, "la marca de emision viaja en el archivo");

        b.borrar(s.idMensaje);
        assertFalse(Files.exists(tmp.resolve("c1").resolve("c1-SM-1-1.msg")));
        assertTrue(b.cargarTodas().isEmpty());
        b.borrar(s.idMensaje);                                   // borrar dos veces no falla
    }

    @Test
    void noDejaTemporalesTrasGuardar(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        b.guardar(senal("c1", "SM-1", 1), "NORMAL", "REAL");
        b.siguienteSeq("SM-1");
        try (var archivos = Files.list(tmp.resolve("c1"))) {
            assertTrue(archivos.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void archivoCorruptoSeSaltaYLosDemasSeCargan(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        b.guardar(senal("c1", "SM-1", 1), "NORMAL", "REAL");
        b.guardar(senal("c1", "SM-2", 1), "NORMAL", "REAL");
        Files.writeString(tmp.resolve("c1").resolve("c1-SM-3-1.msg"), "basura sin formato");
        Files.writeString(tmp.resolve("c1").resolve("c1-SM-4-1.msg"), "idMensaje=c1-SM-4-1\norigenId=SM-4\nseq=1\nlectura=a|b\n");

        List<BandejaSalida.Guardada> cargadas = new BandejaSalida(tmp, "c1").cargarTodas();   // no lanza
        assertEquals(2, cargadas.size());
    }

    @Test
    void elSeqEmpiezaEn1PorMedidorYContinuaTrasReinicioAunqueSeHayaBorrado(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        assertEquals(1, b.siguienteSeq("SM-1"));
        assertEquals(2, b.siguienteSeq("SM-1"));
        assertEquals(1, b.siguienteSeq("SM-2"));
        // ninguna senal en disco (ya confirmadas y borradas): el seq debe continuar igual
        BandejaSalida reinicio = new BandejaSalida(tmp, "c1");
        assertEquals(3, reinicio.siguienteSeq("SM-1"));
        assertEquals(2, reinicio.siguienteSeq("SM-2"));
        assertEquals(1, reinicio.siguienteSeq("SM-9"));
    }

    @Test
    void sinArchivoDeSecuenciasElSeqSeRecuperaDeLosMsg(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        b.guardar(senal("c1", "SM-1", 7), "NORMAL", "REAL");
        BandejaSalida reinicio = new BandejaSalida(tmp, "c1");        // no existe secuencias.properties
        reinicio.cargarTodas();
        assertEquals(8, reinicio.siguienteSeq("SM-1"));
    }

    @Test
    void cargarBorraLosTemporalesHuerfanos(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        Path huerfano = tmp.resolve("c1").resolve("c1-SM-1-1.msg.tmp");
        Files.writeString(huerfano, "a medio escribir");
        assertTrue(b.cargarTodas().isEmpty());
        assertFalse(Files.exists(huerfano));
    }

    @Test
    void conVariosHilosLosSeqSonUnicosYEnDiscoQuedaElMayor(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        int hilos = 8, porHilo = 50;
        java.util.Set<Long> vistos = java.util.concurrent.ConcurrentHashMap.newKeySet();
        Thread[] ts = new Thread[hilos];
        for (int i = 0; i < hilos; i++) {
            ts[i] = new Thread(() -> { for (int k = 0; k < porHilo; k++) vistos.add(b.siguienteSeq("SM-1")); });
            ts[i].start();
        }
        for (Thread t : ts) t.join();
        assertEquals(hilos * porHilo, vistos.size());
        assertEquals(hilos * porHilo + 1, new BandejaSalida(tmp, "c1").siguienteSeq("SM-1"),
                "tras reiniciar el seq continua desde el mayor asignado");
    }

    @Test
    void corridasDistintasNoSeMezclan(@TempDir Path tmp) throws Exception {
        new BandejaSalida(tmp, "c1").guardar(senal("c1", "SM-1", 1), "NORMAL", "REAL");
        assertTrue(new BandejaSalida(tmp, "c2").cargarTodas().isEmpty());
    }

    @Test
    void rechazaUnIdQueNoSirveComoNombreDeArchivo(@TempDir Path tmp) throws Exception {
        BandejaSalida b = new BandejaSalida(tmp, "c1");
        SenalCritica mala = senal("c1", "SM/1", 1);
        assertThrows(IllegalArgumentException.class, () -> b.guardar(mala, "NORMAL", "REAL"));
    }
}
