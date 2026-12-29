#pragma once
#include <Ice/BuiltinSequences.ice>
module SmartGrid
{
  // ---- Datagrama R12 ----
  struct Lectura { string meterId; string transformerId; long tsMedicion; double voltajeRms;
                   double potenciaActivaKw; double energiaAcumuladaKwh; string codigoEvento; long tsEmision; };
  sequence<Lectura> Lecturas;
  struct SenalCritica { string idMensaje; string origenId; long seq; Lectura lectura; };   // idMensaje = idCorrida + "-" + origenId + "-" + seq (evita colisiones entre corridas)
  sequence<SenalCritica> SenalesCriticas;
  struct ReporteCampo { string idReporte; long fechaHora; string tecnicoId; string transformerId; string meterId;
                        string tipoEvento; string prioridad; string estadoAtencion; long tsEmision; };

  exception ErrorAmi { string razon; };
  exception AccesoDenegado extends ErrorAmi {};
  exception ServicioNoDisponible extends ErrorAmi {};
  exception ColaLlena extends ErrorAmi {};

  // ---- Ingesta (C1+C2): monolito y distribuida ----
  interface Ingesta { int recibirLote(string idCorrida, Lecturas lote) throws ErrorAmi; };     // devuelve aceptadas
  // ---- Reliable Messaging, destino (solo distribuida) ----
  interface ReceptorConfiable { Ice::StringSeq entregar(string idCorrida, SenalesCriticas s) throws ErrorAmi; }; // ids confirmados
  // ---- C7 ----
  interface GestorReportesCampo { idempotent void registrarReporte(ReporteCampo r) throws ErrorAmi; };

  // ---- Asynchronous Queuing (solo distribuida) ----
  enum Prioridad { PrioridadAlta, PrioridadNormal };
  struct MensajeCola { Prioridad prioridad; string idCorrida; string idMensaje; Lecturas lecturas; long tsEncolado; };
  sequence<MensajeCola> MensajesCola;
  interface ColaProductor  { void encolar(MensajeCola m) throws ColaLlena; };
  interface ColaConsumidor { MensajesCola tomar(int maximo, int esperaMs); idempotent int profundidad(); };
  interface ColaDatagramas extends ColaProductor, ColaConsumidor {};

  // ---- Estado de la red / Observer ----
  enum EstadoOperativo { Normal, Alerta, Critico, SinServicio, SinDatos };
  struct EstadoTransformador { string transformerId; string circuitId; string zona; EstadoOperativo estado;
                               string ultimoEvento; long tsMedicion; long tsEmisionOrigen; };
  sequence<EstadoTransformador> EstadosTransformador;
  struct Credencial { string token; Ice::StringSeq zonas; };      // zonas: las rellena ProxyAcceso (o el monolito), nunca el cliente
  interface ObservadorEstado { void estadoCambiado(EstadosTransformador cambios); };
  interface ServicioEstadoRed {
    EstadosTransformador suscribir(Credencial c, ObservadorEstado* obs) throws AccesoDenegado; // devuelve la foto inicial
    idempotent void cancelar(ObservadorEstado* obs);
    idempotent EstadosTransformador consultarEstado(Credencial c) throws AccesoDenegado; };
  interface PublicadorEstado { void publicarCambios(EstadosTransformador cambios); };        // interna: procesador -> C9

  // ---- Seguridad C13-C15 ----
  enum Rol { Operador, Analista, Administrador };
  struct Sesion { string token; string usuario; Rol rol; Ice::StringSeq zonas; };
  interface GestorSesion { Sesion iniciarSesion(string usuario, string clave) throws AccesoDenegado; idempotent void cerrarSesion(string token); };

  // ---- Analítica R7 ----
  struct ParametrosAnalitica { int mesDesde; int mesHasta; Ice::StringSeq transformadores; /* vacio = todos */ int trabajadores; };
  struct BalanceTransformador { string transformerId; string circuitId; int mes; double energiaInyectadaKwh;
      double energiaMedidoresKwh; double perdidasKwh; double porcentajePerdidas; string clasificacion;
      int medidoresConDatos; int medidoresEsperados; int eventosCampo; };
  sequence<BalanceTransformador> BalancesTransformador;
  struct BalanceCircuito { string circuitId; int mes; double energiaInyectadaKwh; double energiaMedidoresKwh;
      double perdidasKwh; double porcentajePerdidas; int transformadoresCriticos; };
  sequence<BalanceCircuito> BalancesCircuito;
  struct ResultadoAnalitica { string idCorrida; string implementacion; int trabajadores; long duracionMs;
      BalancesTransformador porTransformador; BalancesCircuito porCircuito;
      Ice::StringSeq transformadoresCriticos; Ice::StringSeq circuitosCriticos;
      long cpuMsTotal; long memPicoMb; int tareasReasignadas; int filasSinCuadrar;
      string parametros; string cargaMaquina; };

  // ---- Persistencia C3 y topologia (adenda 9b) ----
  struct EventoRed { string meterId; string transformerId; long tsMedicion; string codigoEvento;
                     string categoria; int prioridad; /* 1 = la mas alta */
                     string idMensaje; long tsEmision; };
  sequence<EventoRed> EventosRed;
  struct Circuito { string circuitId; string nombre; string subestacionId; string zona; double tensionNominalKv; };
  struct Transformador { string transformerId; string circuitId; string macromedidorId; double capacidadKva; double latitud; double longitud; string barrio; };
  struct Medidor { string meterId; string transformerId; string tipoUsuario; double latitud; double longitud; int estrato; };
  sequence<Circuito> Circuitos; sequence<Transformador> Transformadores; sequence<Medidor> Medidores;
  struct Topologia { Circuitos circuitos; Transformadores transformadores; Medidores medidores; };
  struct UsuarioRegistrado { string usuario; string claveHash; Rol rol; Ice::StringSeq zonas; };

  interface RepositorioDatosRed {                                   // C3
    void guardarLecturas(string idCorrida, Lecturas lote) throws ErrorAmi;          // batch JDBC
    void guardarEventos(string idCorrida, EventosRed eventos) throws ErrorAmi;
    // Devuelve los idMensaje que quedan PENDIENTES (nuevos, o ya registrados pero aun sin procesar).
    idempotent Ice::StringSeq registrarEnBandeja(string idCorrida, SenalesCriticas s) throws ErrorAmi;
    idempotent void marcarProcesadas(Ice::StringSeq idsMensaje) throws ErrorAmi;
    // En UNA transaccion: marca PROCESADO los idsMensaje que seguian PENDIENTES e inserta solo los eventos
    // cuyo idMensaje acaba de reclamar. Reprocesar el mismo lote no duplica nada. Devuelve cuantos eventos inserto.
    idempotent int guardarEventosCriticos(string idCorrida, EventosRed eventos, Ice::StringSeq idsMensaje) throws ErrorAmi;
    idempotent SenalesCriticas pendientesBandeja(int maximo) throws ErrorAmi;      // paginado
    idempotent void guardarEstados(EstadosTransformador estados) throws ErrorAmi;
    idempotent EstadosTransformador obtenerEstados() throws ErrorAmi;      // recuperacion al reiniciar C9
    idempotent Topologia obtenerTopologia() throws ErrorAmi;
    idempotent UsuarioRegistrado buscarUsuario(string usuario) throws AccesoDenegado, ErrorAmi;
    idempotent void guardarResultado(ResultadoAnalitica r, long inicioMs) throws ErrorAmi;   // inicioMs = inicio real de la corrida (epoch ms)
    idempotent BalancesTransformador consultarBalance(string idCorrida, int mes) throws ErrorAmi;   // mes <= 0 = todos
    idempotent void guardarReporte(ReporteCampo r) throws ErrorAmi;
  };

  interface ServicioAnalitica {
    ResultadoAnalitica ejecutarBalanceAnual(Credencial c, ParametrosAnalitica p) throws AccesoDenegado, ErrorAmi;
    idempotent BalancesTransformador consultarBalance(Credencial c, string idCorrida, int mes) throws AccesoDenegado, ErrorAmi; };

  // ---- Master-Worker + Separable Dependencies (solo distribuida) ----
  struct Segmento { string deviceId; long offsetInicio; long offsetFin; };
  sequence<Segmento> Segmentos;
  struct TareaBalance { string idTarea; string transformerId; string circuitId; string macromedidorId;
                        int mesDesde; int mesHasta;
                        int medidoresEsperados; /* de la topologia (no de los segmentos que haya) */
                        Segmentos segmentos;
                        string metodoEnergia; /* nombre del enum MetodoEnergia; lo pone FabricaTareas, el trabajador no lo lee de su .cfg */ };
  sequence<TareaBalance> TareasBalance;
  interface MaestroAnalitica {
    TareasBalance pedirTareas(string idCorrida, string workerId, int maximo);   // vacío = no quedan
    idempotent void entregarResultado(string idCorrida, string workerId, string idTarea, BalancesTransformador parciales, long cpuMs);
    idempotent void reportarFallo(string idCorrida, string workerId, string idTarea, string razon); };
  interface TrabajadorAnalitica { void iniciar(string idCorrida, MaestroAnalitica* maestro); };  // retorna ya; luego hace pull

  // ---- Broker ----
  interface RegistroServicios {
    idempotent void registrar(string tipo, string idInstancia, Object* servicio);
    idempotent void retirar(string tipo, string idInstancia);
    idempotent Object* localizar(string tipo) throws ServicioNoDisponible;      // por turnos entre instancias
    idempotent Ice::ObjectProxySeq localizarTodos(string tipo); };

  // ---- R14: consulta externa (Proxy de proteccion) ----
  struct IndiceCalidad { string zona; int mes; double energiaInyectadaKwh; double energiaMedidoresKwh;
      double porcentajePerdidas; int transformadoresAltoRiesgo; int eventosCorte; int eventosHundimiento; };
  sequence<IndiceCalidad> IndicesCalidad;
  struct ConsumoMensual { string transformerId; int mes; double energiaKwh; int medidoresConDatos; int medidoresEsperados; };
  sequence<ConsumoMensual> HistorialConsumo;
  interface ConsultaExterna {
    idempotent IndicesCalidad consultarIndices(Credencial c, string zona, int mesDesde, int mesHasta) throws AccesoDenegado, ErrorAmi;
    idempotent HistorialConsumo consultarHistorialConsumo(Credencial c, string zona, int mesDesde, int mesHasta) throws AccesoDenegado, ErrorAmi; };
};
