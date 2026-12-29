package ami.comun.csv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Lector CSV minimo (sin comillas) compartido por los lectores de este paquete. */
final class Csv {
    private Csv() { }

    /** Una fila con su numero de linea, para dar mensajes de error utiles. */
    static final class Fila {
        final Path archivo;
        final int linea;
        final String[] campos;

        Fila(Path archivo, int linea, String[] campos) {
            this.archivo = archivo;
            this.linea = linea;
            this.campos = campos;
        }

        String texto(int i) {
            return campos[i];
        }

        int entero(int i) {
            try {
                return Integer.parseInt(campos[i]);
            } catch (NumberFormatException e) {
                throw error(i, "entero");
            }
        }

        double decimal(int i) {
            try {
                return Double.parseDouble(campos[i]);
            } catch (NumberFormatException e) {
                throw error(i, "numero");
            }
        }

        private IllegalArgumentException error(int i, String tipo) {
            return new IllegalArgumentException(archivo + ", linea " + linea + ": la columna " + (i + 1)
                    + " no es un " + tipo + ": '" + campos[i] + "'");
        }
    }

    /** Lee el archivo en UTF-8, salta la cabecera y exige exactamente {@code columnas} columnas por fila. */
    static List<Fila> leer(Path archivo, int columnas) {
        List<String> lineas;
        try {
            lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("No se pudo leer " + archivo + ": " + e.getMessage(), e);
        }
        List<Fila> filas = new ArrayList<>();
        boolean cabeceraVista = false;               // la cabecera es la primera linea NO en blanco
        for (int i = 0; i < lineas.size(); i++) {
            String linea = lineas.get(i);
            if (i == 0 && !linea.isEmpty() && linea.charAt(0) == '﻿') {
                linea = linea.substring(1);          // quita la marca BOM
            }
            if (linea.isBlank()) {
                continue;
            }
            if (linea.indexOf('"') >= 0) {
                throw new IllegalArgumentException(archivo + ", linea " + (i + 1)
                        + ": hay comillas y este lector no las soporta: " + linea);
            }
            String[] campos = linea.split(",", -1);
            if (campos.length != columnas) {
                throw new IllegalArgumentException(archivo + ", linea " + (i + 1) + ": se esperaban " + columnas
                        + " columnas y hay " + campos.length + ": " + linea);
            }
            if (!cabeceraVista) {
                cabeceraVista = true;
                continue;                             // cabecera
            }
            for (int c = 0; c < campos.length; c++) {
                campos[c] = campos[c].trim();
            }
            filas.add(new Fila(archivo, i + 1, campos));
        }
        return filas;
    }
}
