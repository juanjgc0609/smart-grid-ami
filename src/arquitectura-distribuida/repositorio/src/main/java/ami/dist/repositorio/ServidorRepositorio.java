package ami.dist.repositorio;

import ami.comun.consulta.CalculadorIndices;
import ami.comun.ice.*;
import ami.comun.persistencia.*;
import ami.comun.csv.LectorTopologiaCsv;
import ami.comun.dominio.MapaTopologia;
import com.zeroc.Ice.Properties;
import java.nio.file.Path;
import java.util.Set;

public final class ServidorRepositorio {
    static RepositorioDatos crear(Properties p) {
        return switch(p.getPropertyWithDefault("Ami.Repositorio","jdbc")) {
            case "jdbc" -> new RepositorioJdbc(ConexionBD.desde(p),ConexionBD.tamanoGrupoDesde(p));
            case "memoria" -> {
                var t=LectorTopologiaCsv.leer(Path.of(p.getPropertyWithDefault("Ami.Dataset","datos-muestra/m1")));
                var m=new RepositorioMemoria(); m.cargarTopologia(t);
                m.sembrarUsuariosDemo(new MapaTopologia(t).zonas()); yield m;
            }
            default -> throw new IllegalArgumentException("Ami.Repositorio debe ser jdbc o memoria");
        };
    }
    static RepositorioDatosRedI publicar(ArranqueServicio s,RepositorioDatos datos) {
        s.alApagar(datos::cerrar);
        var servant=new RepositorioDatosRedI(datos);
        s.agregar(servant,"RepositorioDatosRed"); s.anunciar("RepositorioDatosRed","RepositorioDatosRed");
        s.metrica("llamadas",servant::llamadas); s.metrica("errores",servant::errores);
        s.metrica("lecturasGuardadas",servant::lecturasGuardadas);
        s.metrica("eventosGuardados",servant::eventosGuardados);
        s.metrica("criticosInsertados",servant::criticosInsertados);
        publicarConsultaExterna(s,datos);
        return servant;
    }
    // Limitacion: el RealSubject confia en las zonas de la credencial que le pasa el Proxy; la proteccion depende de que
    // el puerto del repositorio solo sea accesible desde la maquina de acceso (como estado-red, regla C5; sin IceSSL).
    // R14, Proxy de proteccion: este es el RealSubject. Solo se anuncia como ConsultaExterna.Interno (lo localiza acceso).
    static void publicarConsultaExterna(ArranqueServicio s,RepositorioDatos datos) {
        var corrida=s.props().getProperty("Ami.CorridaPublicada"); // vacio = la ultima corrida guardada
        // mapa null: la topologia se lee del repositorio en la primera consulta
        var consulta=new ConsultaExternaI(new CalculadorIndices(datos,null,corrida));
        s.agregar(consulta,"ConsultaExterna"); s.anunciar("ConsultaExterna.Interno","ConsultaExterna");
        s.metrica("consultasExternas",consulta::consultas);
    }
    public static void main(String[] args) {
        var p=ConfigServicio.cargar(args,"repositorio",Set.of("Ami.Repositorio","Ami.Dataset","Bd.Url","Bd.Usuario","Bd.Grupo","Ami.CorridaPublicada"));
        var s=new ArranqueServicio("repositorio","Repositorio",p);
        try { publicar(s,crear(p)); s.activar(); s.esperarYApagar(); }
        finally { s.close(); }
    }
}
