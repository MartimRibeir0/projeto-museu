using System;
using System.Collections.Generic;
using UnityEditor;
using UnityEngine;

/// <summary>
/// Autoverificação da API, máquina de estados e representação virtual de dispositivos (T102–T104) sem servidor:
///   Unity.exe -batchmode -quit -projectPath museum-unity -executeMethod DeviceApiCheck.Run -logFile -
/// </summary>
public static class DeviceApiCheck
{
    [MenuItem("Museu/Verificar API de dispositivos")]
    public static void Run()
    {
        // 1. Parse de GET /devices incluindo observedState null (não pode fingir false/true).
        const string devicesJson =
            "[" +
            "{\"id\":\"00000000-0000-4000-8000-0000000000a1\",\"kind\":\"sensor\",\"name\":\"Temperatura da exposição\",\"online\":true,\"lastSeen\":\"2026-11-22T14:05:00Z\",\"observedState\":null}," +
            "{\"id\":\"00000000-0000-4000-8000-0000000000a2\",\"kind\":\"light\",\"name\":\"Luz da exposição\",\"online\":true,\"lastSeen\":\"2026-11-22T14:06:00Z\",\"observedState\":{\"on\":true}}," +
            "{\"id\":\"00000000-0000-4000-8000-0000000000a3\",\"kind\":\"fan\",\"name\":\"Ventoinha da exposição\",\"online\":false,\"lastSeen\":null,\"observedState\":{\"on\":false}}" +
            "]";
        var devices = DeviceApi.ParseDevices(devicesJson);
        Check(devices.Count == 3, "3 dispositivos lidos");
        Check(devices[0].kind == "sensor" && devices[0].online && !devices[0].hasObservedOn, "sensor com observedState null");
        Check(devices[1].kind == "light" && devices[1].hasObservedOn && devices[1].IsConfirmedOn, "luz ligada confirmada");
        Check(devices[2].kind == "fan" && !devices[2].online && devices[2].hasObservedOn && !devices[2].IsConfirmedOn, "ventoinha offline desligada");

        // 2. Parse de GET /devices/{id}/readings/latest e formatação sem inventar valores.
        var reading = DeviceApi.ParseReading("{\"value\":21.4,\"unit\":\"C\",\"measuredAt\":\"2026-11-22T14:05:00Z\"}");
        Check(reading != null && Math.Abs(reading.value - 21.4f) < 0.001f && reading.unit == "C", "leitura de temperatura");
        Check(DeviceApi.FormatTemperature(reading) == "21.4 °C", "formatação de temperatura");
        Check(DeviceApi.FormatTemperature(null).Contains("--"), "sem leitura não inventa temperatura");

        // 3. Corpo de POST /devices/{id}/commands: estado desejado explícito + commandId idempotente.
        string bodyOn = DeviceApi.BuildCommandBody(true, "11111111-1111-4111-8111-111111111111");
        Check(bodyOn == "{\"desiredState\":{\"on\":true},\"commandId\":\"11111111-1111-4111-8111-111111111111\"}", "corpo comando ON");
        string bodyOff = DeviceApi.BuildCommandBody(false, "22222222-2222-4222-8222-222222222222");
        Check(bodyOff == "{\"desiredState\":{\"on\":false},\"commandId\":\"22222222-2222-4222-8222-222222222222\"}", "corpo comando OFF");

        // 4. Regra T104: só status "confirmed" com observedState altera o estado do dispositivo no museu.
        var light = devices[1]; // atualmente confirmed ON
        var sentCmd = DeviceApi.ParseCommand("{\"id\":\"c1\",\"deviceId\":\"00000000-0000-4000-8000-0000000000a2\",\"desiredState\":{\"on\":false},\"status\":\"sent\",\"observedState\":null}");
        Check(!DeviceApi.IsTerminalStatus(sentCmd.status), "sent não é terminal");
        Check(!DeviceApi.ApplyCommandResult(light, sentCmd) && light.IsConfirmedOn, "sent não altera estado visual");

        var failedCmd = DeviceApi.ParseCommand("{\"id\":\"c1\",\"deviceId\":\"00000000-0000-4000-8000-0000000000a2\",\"desiredState\":{\"on\":false},\"status\":\"failed\",\"observedState\":{\"on\":false}}");
        Check(DeviceApi.IsTerminalStatus(failedCmd.status), "failed é terminal");
        Check(!DeviceApi.ApplyCommandResult(light, failedCmd) && light.IsConfirmedOn, "failed não altera estado visual");

        var timeoutCmd = DeviceApi.ParseCommand("{\"id\":\"c1\",\"deviceId\":\"00000000-0000-4000-8000-0000000000a2\",\"desiredState\":{\"on\":false},\"status\":\"timeout\",\"observedState\":null}");
        Check(DeviceApi.IsTerminalStatus(timeoutCmd.status), "timeout é terminal");
        Check(!DeviceApi.ApplyCommandResult(light, timeoutCmd) && light.IsConfirmedOn, "timeout não altera estado visual");

        // 5. Projeção da representação virtual (TwinDeviceVisuals.ComputeSnapshot):
        //    - Luz confirmada ON, ventoinha offline OFF, sensor com leitura real e comando falhado na luz.
        var readings = new Dictionary<string, DeviceApi.ReadingState> { [devices[0].id] = reading };
        var feedbacks = new Dictionary<string, DeviceApi.CommandFeedback>
        {
            [light.id] = new DeviceApi.CommandFeedback { desiredOn = false, status = "failed", message = "Falhou", inFlight = false },
        };
        var snap = TwinDeviceVisuals.ComputeSnapshot(devices, readings, feedbacks, null, false);
        Check(snap.lightConfirmedOn && snap.lightIndicator == TwinDeviceVisuals.IndicatorMode.Error, "falha de comando não apaga luz confirmada ON e mostra indicador de erro");
        Check(Math.Abs(snap.frameLightIntensity - TwinDeviceVisuals.FrameLightConfirmedOnIntensity) < 0.001f, "iluminação de quadros reflete luz confirmada ON");
        Check(!snap.fanConfirmedOn && snap.fanIndicator == TwinDeviceVisuals.IndicatorMode.Offline, "ventoinha offline permanece parada com indicador offline");
        Check(snap.hasTemperature && Math.Abs(snap.temperatureC - 21.4f) < 0.001f && snap.temperatureNormalized > 0f && snap.temperatureNormalized < 1f, "sensor reflete temperatura real medida");

        //    - Após confirmação OFF na luz e remoção da leitura do sensor: luz apaga e temperatura nunca é inventada.
        var confirmedCmd = DeviceApi.ParseCommand("{\"id\":\"c2\",\"deviceId\":\"00000000-0000-4000-8000-0000000000a2\",\"desiredState\":{\"on\":false},\"status\":\"confirmed\",\"observedState\":{\"on\":false}}");
        Check(DeviceApi.IsTerminalStatus(confirmedCmd.status), "confirmed é terminal");
        Check(DeviceApi.ApplyCommandResult(light, confirmedCmd) && !light.IsConfirmedOn, "confirmed atualiza estado visual");
        feedbacks[light.id] = new DeviceApi.CommandFeedback { desiredOn = false, status = "confirmed", message = "Confirmado", inFlight = false };
        readings.Clear();
        var snapOff = TwinDeviceVisuals.ComputeSnapshot(devices, readings, feedbacks, null, false);
        Check(!snapOff.lightConfirmedOn && snapOff.lightIndicator == TwinDeviceVisuals.IndicatorMode.ConfirmedOff, "luz virtual apaga após confirmação OFF");
        Check(Math.Abs(snapOff.frameLightIntensity - TwinDeviceVisuals.FrameLightConfirmedOffIntensity) < 0.001f, "iluminação de quadros reduz após confirmação OFF");
        Check(!snapOff.hasTemperature && snapOff.temperatureNormalized == 0f && snapOff.temperatureDisplay == "-- °C", "sem leitura não inventa temperatura nem barra térmica");

        // 6. Configuração remota do intervalo de leitura do sensor (T112)
        string bodyInt = DeviceApi.BuildIntervalCommandBody(15, "33333333-3333-4333-8333-333333333333");
        Check(bodyInt == "{\"desiredState\":{\"readingIntervalSeconds\":15},\"commandId\":\"33333333-3333-4333-8333-333333333333\"}", "corpo comando intervalo sensor");
        bool outOfRangeThrew = false;
        try { DeviceApi.BuildIntervalCommandBody(1, "44444444-4444-4444-8444-444444444444"); }
        catch (ArgumentOutOfRangeException) { outOfRangeThrew = true; }
        Check(outOfRangeThrew, "intervalo abaixo do mínimo recusado");
        var sensorCmd = DeviceApi.ParseCommand("{\"id\":\"c3\",\"deviceId\":\"00000000-0000-4000-8000-0000000000a1\",\"desiredState\":{\"readingIntervalSeconds\":15},\"status\":\"confirmed\",\"observedState\":{\"readingIntervalSeconds\":15}}");
        Check(sensorCmd.hasDesiredInterval && sensorCmd.desiredIntervalSeconds == 15 && sensorCmd.hasObservedInterval && sensorCmd.observedIntervalSeconds == 15, "parse comando intervalo");
        Check(DeviceApi.ApplyCommandResult(devices[0], sensorCmd) && devices[0].hasReadingInterval && devices[0].readingIntervalSeconds == 15, "intervalo confirmado aplicado ao sensor");

        // 7. Parse de museumContext JSON (contracts/v1.md §5)
        string apiUrl = DeviceApi.ParseContextField("{\"exhibitionId\":\"e1\",\"apiBaseUrl\":\"http://10.0.2.2:8000/api/v1\",\"sessionToken\":\"tok\"}", "apiBaseUrl");
        Check(apiUrl == "http://10.0.2.2:8000/api/v1", "apiBaseUrl de museumContext");

        // 8. Cor, branco e brilho da luz.
        Check(LightPalette.DesiredJson(LightPalette.Pick.Color, new Vector2(0f, 0f)) == "{\"on\":true,\"color\":\"#FF0000\"}", "vermelho no canto de baixo");
        Check(LightPalette.DesiredJson(LightPalette.Pick.Color, new Vector2(0.5f, 1f)) == "{\"on\":true,\"color\":\"#FFFFFF\"}", "branco no topo da paleta");
        Check(LightPalette.DesiredJson(LightPalette.Pick.White, new Vector2(1f, 0f)) == "{\"on\":true,\"colorTemperature\":6500}", "branco frio");
        Check(LightPalette.DesiredJson(LightPalette.Pick.Brightness, Vector2.zero) == "{\"on\":true,\"brightness\":1}", "brilho mínimo não apaga");
        Check(light.look == null, "luz sem brilho não mostra faixas");
        var colorCmd = DeviceApi.ParseCommand("{\"id\":\"c4\",\"status\":\"confirmed\",\"observedState\":{\"on\":true,\"brightness\":40,\"color\":\"#3366CC\"}}");
        Check(DeviceApi.ApplyCommandResult(light, colorCmd) && light.look.brightness == 40 && light.look.color == "#3366CC", "cor confirmada aplicada");
        var snapColor = TwinDeviceVisuals.ComputeSnapshot(devices, readings, feedbacks, null, false);
        Check(snapColor.lightLook.ToColor().b > snapColor.lightLook.ToColor().r && snapColor.monitorSummary.Contains("#3366CC"), "cor chega ao gémeo");

        Debug.Log("[DeviceApiCheck] ok");
    }

    static void Check(bool ok, string what)
    {
        if (!ok) throw new Exception($"[DeviceApiCheck] falhou: {what}");
    }
}
