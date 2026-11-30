# Dynavin MCU / CAN-box message ids

Source: constants in the head unit's own code (framework `android.dynavin.protocol.ProtocolCmd` and the Dnv apps'
`com.dnv.protocol.defined.Public_E_ProtOS.E_ProtOS`), extracted from the vdex files the probe copied on 2026-11-29.
Messages arrive through `IDynavinOsManager.RPC_RequestMcuInfoChangedListener` as `McuOriginalInfo`
(cmdId, cmdType, length, data; data is a fixed-size buffer, only the first `length` bytes count).
cmdType seen: 1 = sent by the head unit (to MCU / CAN box), 2 = report from the MCU.

## Seen on the 2013 Mustang (drive 2026-11-29 17:26-17:32, `mcu_20261129_172634.txt`)

| id | name | what was seen |
|---|---|---|
| `0x00000` | E_ProtOS_Sync | `66 00 00 01` every ~1 s (sent by the head unit) |
| `0x00010` | E_ProtOS_Heartbeat | `15 53 01 20` every ~2 s; byte 1 bit 0x40 + byte 2 bit 0x01 = headlights, byte 1 bit 0x04 = reverse (see the guided capture below) |
| `0x80002` | E_ProtOS_MCU_LOG_SEND_TIME | u16 LE counter +2 every 2 s (MCU log clock) |
| `0x50501` | E_ProtOS_Can_NaviSync_Towards | u16 LE heading 0-359° once a second while moving (sent by the head unit to the CAN box; matches turns, not speed) |
| `0x10500` | E_ProtOS_Key | 8-byte key events, burst of 14 at 17:27:20 (button presses) |
| `0x50601` | E_ProtOS_Can_SoundSet_Value | `10 2A` / `70 00` / `60 00` (sound settings sent to the CAN box) |
| `0x58800` | E_ProtOS_Can_OutTemp_Value | `01 00 E0 01 E0 01` = 0x01E0 = 480 → **48.0 °F outside temperature** (0.1 °F; OBD ambient said 9 °C); later 490 = 49.0 °F |

Nothing with engine data, tire pressures, steering angle or fuel range was sent by this car's CAN box in that drive.

## Guided capture (2026-11-29 18:27-18:39, `mcu_20261129_182711.txt`, 35 marked steps)

Messages between the "STEP k DONE" mark and the next mark belong to the action of step k+1.

**What the car reports (cmdType 2):**

| id | Layout | Decoded from |
|---|---|---|
| `0x00010` Heartbeat | `15 53 01 20`. Byte 1 bit `0x40` + byte 2 bit `0x01` = **headlights / dash illumination** (cleared when the headlights went off, back when on). Byte 1 bit `0x04` = **reverse** (set for the 4.5 s in reverse, and again while parking after the drive). | steps 2-3, 26, 32 |
| `0x10500` Key | `<u32 LE ms timestamp> <u16 LE key> <u16 LE source>`; key 0 = release. Source `0x11` = steering wheel, `0x02` = car climate panel, `0x01` = head unit | steps 16-29 |
| `0x58500` E_ProtOS_Can_AirInfo | `<flags> 01 <mode> <fan/recirc> <b4> <b5> <temp u16 LE, 0.1 °F> FF FF FF FF 00 FF 00 00`. Byte 0: `0x80` = A/C on (`0x41` ↔ `0x81`). Byte 3 high nibble = **fan speed** (3..7), bit `0x02` = **recirculation**. Byte 2/4/5 change with the air-direction button (`61 … 50 11` ↔ `51 … 60 12`). Set temperature 700 → 820 → 720 = **70.0 → 82.0 → 72.0 °F**, 1 °F per press | steps 27-29 |
| `0x58800` OutTemp | 0.1 °F: 490 → 500 → 490 → 480 → 470 → 460 during the drive (OBD ambient said 8 °C = 46.4 °F) | drive |

Key codes (`android.dynavin.protocol.McuKey`, values from its `<clinit>`): `0x0C` Vol_Add, `0x14` Vol_Minus, `0x0E` Next,
`0x15` Prev, `0x18` Mode, `0x02` Src; climate `0x192` AirLeftTempAdd, `0x193` AirLeftTempMinus, `0x194` AirFrontWinHeat,
`0x196` AirWindDirection, `0x197` AirAC, `0x199` AirFanSpeedAdd, `0x19A` AirFanSpeedMinus, `0x19B` AirInnerLoop (recirc).
The wheel buttons are a resistor ladder: each press first shows a brief neighbouring code (~60 ms), then the real one.
The voice button arrives as `0x18` Mode. The phone answer/hang-up and source wheel buttons sent nothing (on this car they
belong to Ford's SYNC module, not the radio wire).

**What the head unit sends (cmdType 1):** `0x50501` compass heading (u16 LE degrees, once a second while moving),
`0x50601` sound settings (sent on reverse, for the parking chime/ducking), `0x50200` media source name (`0B 03 "Aux"`) with
`0x50201` artist / `0x50202` album (empty), sent when the source changed.

A later recording (2026-11-29 21:00, shifting 1-2-3 with SelectShift) had only Sync/Heartbeat/log-time: the CAN box
sends **no gear**. MustangDash estimates the gear from RPM ÷ speed instead (`obd/Gear.kt`).

**Nothing at all** for: high beams, dash dimmer, turn signals, hazards, doors, trunk, steering angle, brake pedal,
handbrake, seatbelt, wipers/washer, vehicle speed or RPM. This car's CAN box only forwards lights, reverse, keys,
climate and outside temperature. The rest would need the HT500 (OBD) or a raw CAN adapter.

## Layouts from Dynavin's own structs (decoded 2026-11-29 night)

The Dnv apps describe each message as a struct (`com.dnv.protocol.defined.Public_Str_*`). dexdump lists fields
alphabetically; the declaration (wire) order was recovered from the constructors: each field is stored with
`iput-object-quick <offset>`, and ART lays out same-type reference fields by name, so sorting the offsets maps
them back to names (`tools/dex_field_order.py`).

**Heartbeat `0x00010` (StrHeartbeatMcu), 1-bit fields packed from bit 0:**

| Bit | Field | On the Mustang |
|---|---|---|
| 0 | workOn | 1 |
| 1 | wantSleep | 0 |
| 2 | synced | 1 |
| 3 | sys_valid | 0 |
| 4 | havaData | 1 |
| 5-6 | powerStatus (2 bits, inferred) | 0 |
| 7 | reserve_1 | 0 |
| 8 | acc (ignition) | 1 |
| 9 | screen | 1 |
| 10 | **reverse** | confirmed (step test) |
| 11 | pdc (parking sensors) | 0 |
| 12 | arm2 | 1 |
| 13 | mute | 0 |
| 14 | **ill** (illumination / headlights) | confirmed (step test) |
| 15 | rcta | 0 |
| 16 | sensor (follows the lights, probably the dark sensor) | 1 at night |
| 17 | handBrake | 0 (never changed: not wired on this car) |
| 18-31 | reserve_2/3, testStatus, acc_pin, acc_can, acc_temp, acc_virtual | byte 3 = `20`: one ACC-source bit; which one is not proven |

Reverse (10) and ill (14) are exactly 4 fields apart in the struct order, which is what anchors the table.

**Sound settings `0x50601` (E_SOUNDSET_TYPE):** `<type> <value>`. `10` = volume (25 = `19`, 42 = `2A`), `20` bass,
`30` treble, `40` middle, `50` subwoofer, `60` balance, `70` fade (`00` = centered); `+1`/`+2` = minus/plus steps.
The head unit re-sends volume/balance/fade on reverse.

**MCU log time `0x80002`:** u16 LE seconds that only count while the unit is on: 18:27 → 21:00 (9,200 s wall
clock with ~25 min parked) advanced 7,680.

**Climate `0x58500` (StrAirInfo) field order:** show_type, open, ac, acMax, auto, auto_type, dual, maxFront, front,
rear, circle (recirc), rear_demister, fan_level, fan_strength, winder_up, winder_head, winder_down, reversed,
temp_unit, temp_left:u16, temp_right:u16, temp_rear:u16, heat_driveSeat, heat_passengerSeat, heat_steel,
heat_windScreen, sync, rearLock. Matching the bytes: byte 3 = circle (bits 0-1, 2 = on), rear demister (2-3),
fan level (4-7); bytes 4-5 = air outlets (winder up/head/down, 2-bit each) then reversed and temp_unit (1 = °F);
bytes 6-7 = temp_left (0.1 °F); 8-9 and 10-11 = `FF FF` (no right/rear zone on this car). Byte 0's top two bits
are A/C (1 = off, 2 = on). The exact bit positions of show_type/open/auto in bytes 0-2 are not pinned down.

## Climate control (sending)

Dynavin's own climate screens send **`0x50700` E_ProtOS_Can_Air_Control**, type 1 (from the head unit), via
`IDynavinOsManager.RPC_SendInfo(McuOriginalInfo)`. Payload = StrAirControl `<control:u8> <value:u8>`, control =
`Public_E_Can.E_AIR_CONTROL`: 10 switch, 11 A/C, 12 A/C max, 13 auto, 15 dual, 16 recirculation, 17 rear demister,
18 sync, 20 max front defrost, 21 front defrost, 22 rear window heat, 23 driver seat heat, 24 passenger seat heat,
25 steering heat, 30 air direction, 31 up, 32 head, 33 down, 40 fan speed, 41 fan +, 42 fan −, 50 left temp,
51 left temp +, 52 left temp −, 53-55 right temp, 56-58 rear temp. `McuOriginalInfo.mCmd` = id (bits 0-28) |
needAck (bit 29) | type (bits 30-31); built with `setCmd(id, needAck, type)`, `setDataLength`, `setMcuData`.

MustangDash sends only 10/11/16/20/21/22/31-33/41/42/51/52 with value 0 or 1 (`McuTap.sendClimate`).
**Confirmed on the car (2026-11-29 night):** the Mustang's CAN box acts on them; value 1 = one button press
(temp +/− and fan +/− step once, the toggles flip). The
climate status (`0x58500`) coming back shows the result; the session log marks each send.

Climate keys seen on the car (McuKey 400 + n): `0x194` front defrost, `0x195` **rear defrost** (user, 2026-11-29
night), `0x192/0x193` temp, `0x196` air direction, `0x197` A/C, `0x199/0x19A` fan, `0x19B` recirc. Set temperature
**HI** arrives as 4090 (409.0 °F); LO not captured yet (the app logs any set temp outside 50-95 °F).

**Quick boot kills apps:** `com.autochips.quickbootmanager` force-stops every app at power-off except a whitelist
(`/system/etc/qb_list.xml`, `app_whitelist`), and seems to restart the app that was in front on resume
(`sys.qb.startapp_onresume`, "would be started when resume"). A force-stopped app gets no broadcasts, so
MustangDash's BOOT_COMPLETED / QB_POWERON receiver can't open it on its own. The probe now dumps qb_list.xml.

The head unit's quick-boot wake broadcasts `autochips.intent.action.QB_POWERON` (also PREQB_POWERON,
QB_POWEROFF, PREQB_POWEROFF); MustangDash listens for it and BOOT_COMPLETED for winter mode / auto-open.

## All ids

| id | name(s) |
|---|---|
| `0x00000` | E_ProtOS_Sync |
| `0x00001` | E_ProtOS_Update |
| `0x00002` | E_ProtOS_Playform |
| `0x00003` | E_ProtOS_Chipinfo |
| `0x00010` | E_ProtOS_Heartbeat |
| `0x00100` | E_ProtOS_GetEncryptInfo |
| `0x00101` | E_ProtOS_ResponseEncryptInfo |
| `0x10000` | E_ProtOS_GetVersion |
| `0x10002` | E_ProtOS_SetCartype |
| `0x10003` | E_ProtOS_GetMcuDate |
| `0x10004` | E_ProtOS_SetKeyType |
| `0x10200` | E_ProtOS_GPIO_Ctrl |
| `0x10300` | E_ProtOS_PanelKey |
| `0x10400` | E_ProtOS_SWC_Key |
| `0x10401` | E_ProtOS_SWC_Reset |
| `0x10402` | E_ProtOS_SWC_State |
| `0x10403` | E_ProtOS_SWC_GetKeys |
| `0x10500` | E_ProtOS_Key |
| `0x11000` | E_ProtOS_Screen_On |
| `0x11001` | E_ProtOS_FanCtrl |
| `0x11002` | E_ProtOS_EmergencyEvent |
| `0x12000` | E_ProtOS_Warning_Status |
| `0x13000` | E_ProtOS_AndroidSleep / E_ProtOS_Android_Sleep |
| `0x14000` | E_ProtOS_Temporary_Screen_On |
| `0x14001` | E_ProtOS_Temporary_Screen_Off |
| `0x15000` | E_ProtOS_UartTest_Request |
| `0x15001` | E_ProtOS_UartTest_Ack |
| `0x15002` | E_ProtOS_AndroidTest_Module |
| `0x15003` | E_ProtOS_AndroidTest_Produce |
| `0x15004` | E_ProtOS_AndroidTest_MCU |
| `0x16000` | E_ProtOS_CanData_SetIds |
| `0x16001` | E_ProtOS_CanData_Status |
| `0x16002` | E_ProtOS_CanData_Message |
| `0x20100` | E_ProtOS_Radio_Set_DualAntenna |
| `0x20200` | E_ProtOS_Radio_Set_AF |
| `0x20201` | E_ProtOS_Radio_Set_AFMode |
| `0x20500` | E_ProtOS_Radio_RdsInfo |
| `0x20600` | E_ProtOS_Radio_Hightcut_Switch |
| `0x20700` | E_ProtOS_Radio_MediaCtr |
| `0x20800` | E_ProtOS_RadioFm_Search_StrongFreqs |
| `0x20801` | E_ProtOS_RadioAmEur_Search_StrongFreqs |
| `0x20802` | E_ProtOS_RadioAmAme_Search_StrongFreqs |
| `0x20900` | E_ProtOS_RadioFm_Freq_Set |
| `0x20901` | E_ProtOS_RadioEur_Freq_Set |
| `0x20902` | E_ProtOS_RadioAmAme_Freq_Set |
| `0x20A00` | E_ProtOS_RadioFm_CurrentPs |
| `0x20B00` | E_ProtOS_RadioFm_CurrentRt |
| `0x20B01` | E_ProtOS_RadioFm_CurrentRtA |
| `0x20B02` | E_ProtOS_RadioFm_CurrentRtB |
| `0x20C00` | E_ProtOS_RadioFm_List_AutoSend |
| `0x20D00` | E_ProtOS_RadioFm_List |
| `0x20D01` | E_ProtOS_RadioFm_List_Pi |
| `0x20D02` | E_ProtOS_RadioFm_List_Ps |
| `0x20E00` | E_ProtOS_Radio_Fm_AFList_AutoSend |
| `0x20F00` | E_ProtOS_Radio_Fm_AFList |
| `0x21000` | E_ProtOS_RadioFm_Ps |
| `0x28000` | E_ProtOS_Radio_TestMode_7751_FR |
| `0x28001` | E_ProtOS_Radio_TestMode_7751_SR |
| `0x28002` | E_ProtOS_Radio_TestMode_6657 |
| `0x30000` | E_ProtOS_Audio_ModuleMute |
| `0x30100` | E_ProtOS_Audio_Loudspeaker |
| `0x30200` | E_ProtOS_Audio_Volume |
| `0x30201` | E_ProtOS_Audio_Volume_Navi |
| `0x30202` | E_ProtOS_Audio_Channel_Main |
| `0x30203` | E_ProtOS_Audio_Channel_Mix |
| `0x30204` | E_ProtOS_Audio_Channel_Main_Volume |
| `0x30205` | E_ProtOS_Audio_Channel_Mix_Volume |
| `0x30300` | E_ProtOS_Audio_Input_PrimaryStr |
| `0x30400` | E_ProtOS_Audio_Input_NavigationStr |
| `0x30500` | E_ProtOS_Audio_LoudOn |
| `0x30600` | E_ProtOS_Audio_Delay |
| `0x30700` | E_ProtOS_Audio_BalanceFade |
| `0x30800` | E_ProtOS_Audio_Bass |
| `0x30900` | E_ProtOS_Audio_Middle |
| `0x30A00` | E_ProtOS_Audio_Treble |
| `0x30B00` | E_ProtOS_Audio_SubWoofer |
| `0x30C00` | E_ProtOS_Audio_GEQ_9Bands |
| `0x30F00` | E_ProtOS_Audio_Beep |
| `0x31010` | E_ProtOS_A_FadeBalance |
| `0x31020` | E_ProtOS_A_Delay |
| `0x31030` | E_ProtOS_A_SpeakerGain |
| `0x31040` | E_ProtOS_A_HPF |
| `0x31050` | E_ProtOS_A_LPF |
| `0x31060` | E_ProtOS_A_P2Bass |
| `0x31070` | E_ProtOS_A_EQMode |
| `0x31080` | E_ProtOS_A_EQ |
| `0x40000` | E_ProtOS_DTV_TouchCtrl |
| `0x40001` | E_ProtOS_DTV_MediaCtrl |
| `0x50000` | E_PortOs_Can_Heartbeat |
| `0x50001` | E_ProtOS_Can_GetVersion |
| `0x50002` | E_ProtOS_Can_GetType |
| `0x50003` | E_ProtOS_Can_GetBuildDate |
| `0x50100` | E_ProtOS_Can_CanData_Send |
| `0x50101` | E_ProtOS_Can_CanInfo_Get |
| `0x50200` | E_ProtOS_Can_Media_Souce |
| `0x50201` | E_ProtOS_Can_Media_Artist |
| `0x50202` | E_ProtOS_Can_Media_Album |
| `0x50203` | E_ProtOS_Can_Media_RadioInfo |
| `0x50300` | E_ProtOS_Can_TimeSync |
| `0x50400` | E_ProtOS_Can_PhoneSync_Status |
| `0x50500` | E_ProtOS_Can_NaviSync_Status |
| `0x50501` | E_ProtOS_Can_NaviSync_Towards |
| `0x50502` | E_ProtOS_Can_NaviSync_Direction |
| `0x50503` | E_ProtOS_Can_NaviSync_CurrentDistance |
| `0x50504` | E_ProtOS_Can_NaviSync_TotalDistance |
| `0x50505` | E_ProtOS_Can_NaviSync_CurrentStreet |
| `0x50506` | E_ProtOS_Can_NaviSync_NextStreet |
| `0x50600` | E_ProtOS_Can_SoundSet_Adjust |
| `0x50601` | E_ProtOS_Can_SoundSet_Value |
| `0x50700` | E_ProtOS_Can_Air_Control |
| `0x50701` | E_ProtOS_Can_Air_Care / E_ProtOS_Can_Air_Care_Control |
| `0x50702` | E_ProtOS_Can_Air_Automatic / E_ProtOS_Can_Air_Automatic_Control |
| `0x50703` | E_ProtOS_Can_Air_SteelWheelheat / E_ProtOS_Can_Air_SteelWheelheat_Control |
| `0x50704` | E_ProtOS_Can_Air_AuxiliaryHeat / E_ProtOS_Can_Air_AuxiliaryHeat_Control |
| `0x50800` | E_ProtOS_Can_Setting_Value |
| `0x50801` | E_ProtOS_Can_Setting_EscSystem / E_ProtOS_Can_Setting_EscSystem_Control |
| `0x50802` | E_ProtOS_Can_Setting_Tyres / E_ProtOS_Can_Setting_Tyres_Control |
| `0x50803` | E_ProtOS_Can_Setting_DriverAssistance / E_ProtOS_Can_Setting_DriverAssistance_Control |
| `0x50804` | E_ProtOS_Can_Setting_ParkAndManoeuvring / E_ProtOS_Can_Setting_ParkAndManoeuvring_Control |
| `0x50805` | E_ProtOS_Can_Setting_Light / E_ProtOS_Can_Setting_Light_Control |
| `0x50806` | E_ProtOS_Can_Setting_MirrorsAndWipers / E_ProtOS_Can_Setting_MirrorsAndWipers_Control |
| `0x50807` | E_ProtOS_Can_Setting_OpenAndClose / E_ProtOS_Can_Setting_OpenAndClose_Control |
| `0x50808` | E_ProtOS_Can_Setting_MultiFuncDisplay / E_ProtOS_Can_Setting_MultiFuncDisplay_Control |
| `0x50809` | E_ProtOS_Can_Setting_TimeAndDate / E_ProtOS_Can_Setting_TimeAndDate_Control |
| `0x5080A` | E_ProtOS_Can_Setting_Unit / E_ProtOS_Can_Setting_Unit_Control |
| `0x5080B` | E_ProtOS_Can_Setting_Factory / E_ProtOS_Can_Setting_Factory_Control |
| `0x50811` | E_ProtOS_Can_Setting_TripInfo_Control |
| `0x50812` | E_ProtOS_Can_Setting_Vehicle_Control |
| `0x50813` | E_ProtOS_Can_Setting_Speed_Control |
| `0x50814` | E_ProtOS_Can_Setting_Time_Control |
| `0x50815` | E_ProtOS_Can_Setting_Display_Control |
| `0x50816` | E_ProtOS_Can_Setting_SafetyAndAssist_Control |
| `0x50817` | E_ProtOS_Can_Setting_ClockAndDate_Control |
| `0x50818` | E_ProtOS_Can_Setting_WipersAndMirrors_Control |
| `0x50819` | E_ProtOS_Can_Setting_Lights_Control |
| `0x5081A` | E_ProtOS_Can_Setting_DoorAndLocks_Control |
| `0x5081B` | E_ProtOS_Can_Setting_System_Control |
| `0x50900` | E_ProtOS_Can_SatRadio_Control |
| `0x51000` | E_ProtOS_Can_DriveModeInfo_Control |
| `0x51001` | E_ProtOS_Can_DriveModeData_Control |
| `0x58100` | E_ProtOS_Can_FrontPdcData |
| `0x58101` | E_ProtOS_Can_RearPdcData |
| `0x58102` | E_ProtOS_Can_LeftPdcData |
| `0x58103` | E_ProtOS_Can_RightPdcData |
| `0x58110` | E_ProtOS_Can_FrontRctaData |
| `0x58111` | E_ProtOS_Can_RearRctaData |
| `0x58200` | E_ProtOS_Can_ILLValue / E_ProtOS_Can_ILL_Value |
| `0x58300` | E_ProtOS_Can_Key / E_ProtOS_Can_Key_Value |
| `0x58400` | E_ProtOS_Can_Angle / E_ProtOS_Can_Angle_Value |
| `0x58500` | E_ProtOS_Can_AirInfo / E_ProtOS_Can_Air_Value |
| `0x58501` | E_ProtOS_Can_Air_Care_Value |
| `0x58502` | E_ProtOS_Can_Air_Automatic_Value |
| `0x58503` | E_ProtOS_Can_Air_SteelWheelheat_Value |
| `0x58504` | E_ProtOS_Can_Air_AuxiliaryHeat_Value |
| `0x58600` | E_ProtOS_Can_ObcData / E_ProtOS_Can_Obc_Value |
| `0x58601` | E_ProtOS_Can_Trip_Info |
| `0x58602` | E_ProtOS_Can_Trip_Value |
| `0x58700` | E_ProtOS_Can_Warn / E_ProtOS_Can_Warning_Tone |
| `0x58701` | E_ProtOS_Can_Warning_Value |
| `0x58702` | E_ProtOS_Can_Warning_Message |
| `0x58800` | E_ProtOS_Can_OutTemp_Value |
| `0x58900` | E_ProtOS_Can_Towards_Value |
| `0x58A00` | E_ProtOS_Can_SOS_Status |
| `0x58B00` | E_ProtOS_Can_CarSetting |
| `0x58C00` | E_ProtOS_Can_SatRadio_CategoryList |
| `0x58C01` | E_ProtOS_Can_SatRadio_ChannelList |
| `0x58C02` | E_ProtOS_Can_SatRadio_Name |
| `0x58C03` | E_ProtOS_Can_SatRadio_Artist |
| `0x58C04` | E_ProtOS_Can_SatRadio_Title |
| `0x58C05` | E_ProtOS_Can_SatRadio_Category |
| `0x58D00` | E_ProtOS_Can_DriveModeInfo_Value |
| `0x58D01` | E_ProtOS_Can_DriveModeData_Comfort |
| `0x58D02` | E_ProtOS_Can_DriveModeData_Normal |
| `0x58D03` | E_ProtOS_Can_DriveModeData_Sport |
| `0x58D05` | E_ProtOS_Can_DriveModeData_Eco |
| `0x58D06` | E_ProtOS_Can_DriveModeData_Cupra |
| `0x58D07` | E_ProtOS_Can_DriveModeData_Individual |
| `0x58E00` | E_ProtOS_Can_CarInfo_RemainDistance |
| `0x58E01` | E_ProtOS_Can_CarInfo_ConvConsumer |
| `0x58E02` | E_ProtOS_Can_CarInfo_VehicleStatus |
| `0x58E03` | E_ProtOS_Can_CarInfo_SinceStart |
| `0x58E04` | E_ProtOS_Can_CarInfo_ExtendedPeriod |
| `0x58E05` | E_ProtOS_Can_CarInfo_SinceRefuel |
| `0x58F00` | E_ProtOS_Can_Setting_Result |
| `0x58F01` | E_ProtOS_Can_Setting_EscSystem_Value |
| `0x58F02` | E_ProtOS_Can_Setting_Tyres_Value |
| `0x58F03` | E_ProtOS_Can_Setting_DriverAssistance_Value |
| `0x58F04` | E_ProtOS_Can_Setting_ParkAndManoeuvringl_Value |
| `0x58F05` | E_ProtOS_Can_Setting_Light_Value |
| `0x58F06` | E_ProtOS_Can_Setting_MirrorsAndWipers_Value |
| `0x58F07` | E_ProtOS_Can_Setting_OpenAndClose_Value |
| `0x58F08` | E_ProtOS_Can_Setting_MultiFuncDisplay_Value |
| `0x58F09` | E_ProtOS_Can_Setting_TimeAndDate_Value |
| `0x58F0A` | E_ProtOS_Can_Setting_Unit_Value |
| `0x58F0B` | E_ProtOS_Can_Setting_Service_Value |
| `0x58F0C` | E_ProtOS_Can_Setting_Vehicle_Value |
| `0x58F0D` | E_ProtOS_Can_Setting_Speed_Value |
| `0x58F0E` | E_ProtOS_Can_Setting_Time_Value |
| `0x58F0F` | E_ProtOS_Can_Setting_Display_Value |
| `0x58F10` | E_ProtOS_Can_Setting_SafetyAndAssist_Value |
| `0x58F11` | E_ProtOS_Can_Setting_ClockAndDate_Value |
| `0x58F12` | E_ProtOS_Can_Setting_WipersAndMirrors_Value |
| `0x58F13` | E_ProtOS_Can_Setting_Lights_Value |
| `0x58F14` | E_ProtOS_Can_Setting_DoorAndLocks_Value |
| `0x58F15` | E_ProtOS_Can_Setting_System_Value |
| `0x5C001` | E_ProtOS_Uart_AckVersion |
| `0x5C002` | E_ProtOS_Uart_AckType |
| `0x5C003` | E_ProtOS_Uart_AckBuildDate |
| `0x60000` | E_ProtOS_UartData |
| `0x60010` | E_ProtOS_UartTest |
| `0x60100` | E_ProtOS_ObdBox |
| `0x60200` | E_ProtOS_ExCanBox |
| `0x60201` | E_ProtOS_ExCanBox_Version_0xF1 |
| `0x60202` | E_ProtOS_ExCanBox_WorkingStatus_0x90 |
| `0x60203` | E_ProtOS_ExCanBox_RadioInfo_0x91 |
| `0x60204` | E_ProtOS_ExCanBox_PowerAmplifierControl_0x93 |
| `0x70000` | RPT_Update_Heartbeat |
| `0x70100` | CMD_Update_LK_Online |
| `0x70200` | CMD_Update_BootMcu |
| `0x70300` | CMD_Update_UpdateMcu |
| `0x70400` | CMD_Update_SYNC |
| `0x70500` | CMD_Update_SN |
| `0x70501` | CMD_Update_ChipID |
| `0x70510` | CMD_Update_FileName |
| `0x70520` | CMD_Update_Start |
| `0x70600` | CMD_Update_Platform |
| `0x70601` | CMD_Update_HardwareVer |
| `0x70700` | CMD_Update_Date |
| `0x70701` | CMD_Update_Version |
| `0x70800` | CMD_Update_Firmware_Length |
| `0x70900` | CMD_Update_Firmware_CRC16 |
| `0x70A00` | CMD_Update_Earse |
| `0x70B00` | CMD_Update_WriteFlash |
| `0x70C00` | CMD_Update_SAVE |
| `0x70D00` | CMD_Update_Reset |
| `0x80000` | E_ProtOS_MCU_LOG_SET_STATUS |
| `0x80001` | E_ProtOS_MCU_LOG_SEND_DATA |
| `0x80002` | E_ProtOS_MCU_LOG_SEND_TIME |
| `0x90000` | E_ProtOS_Cam_ModeState / E_ProtOS_OE_DSP_AMP_SET_VOLUME |
| `0x90001` | E_ProtOS_Cam_ControllerState / E_ProtOS_OE_DSP_AMP_SET_BASS |
| `0x90002` | E_ProtOS_OE_DSP_AMP_SET_MIDDLE |
| `0x90003` | E_ProtOS_OE_DSP_AMP_SET_TREBLE |
| `0x90004` | E_ProtOS_OE_DSP_AMP_SET_SUBWOOFER |
| `0x90005` | E_ProtOS_OE_DSP_AMP_SET_BALANCE |
| `0x90006` | E_ProtOS_OE_DSP_AMP_SET_FADE |
| `0x90100` | E_ProtOS_Cam_Version_Request |
| `0x90101` | E_ProtOS_Cam_Version_Request_Ack |
| `0x90200` | E_ProtOS_Cam_Mode_Request |
| `0x90201` | E_ProtOS_Cam_Mode_Request_Ack |
| `0x90300` | E_ProtOS_Cam_Adjust_Request |
| `0x90301` | E_ProtOS_Cam_Adjust_Request_Ack |
| `0xA0000` | E_ProtOS_Purchase_UUID |
| `0xA0001` | E_ProtOS_Purchase_AES_Key_Request |
| `0xA0002` | E_ProtOS_Purchase_Password_Request |
| `0xA0100` | E_ProtOS_Purchase_Info_Save |
| `0xA0101` | E_ProtOS_Purchase_Info_Get |
