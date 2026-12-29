package ami.web;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

// Punto de entrada del cliente web. Se ejecuta desde proyecto/src (las rutas de los .cfg se cuentan desde ahi):
//   java -jar cliente-web/build/libs/cliente-web.jar --ami.web.cfg=config/cliente-web.cfg
@SpringBootApplication
@EnableScheduling
public class AplicacionWeb {

    public static void main(String[] args) {
        SpringApplication.run(AplicacionWeb.class, args);
    }
}
