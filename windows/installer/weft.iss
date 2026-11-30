; The Windows installer: Weft for the current user, without administrator
; rights, in %LOCALAPPDATA%\Programs\Weft, with a Start menu shortcut and an
; entry in Settings > Apps. The app updates itself in place there
; (src/update.rs): the folder is the user's, so it can replace its own exe.
;
; Built by .github/workflows/app-release.yml:
;   ISCC /DAppVersion=X.Y.Z /DSourceExe=<weft-windows.exe> [/DSetupIcon=<weft.ico>]
;        /O<output dir> windows/installer/weft.iss
; which writes Weft-X.Y.Z-windows-setup.exe.
;
; Parameters the app passes when a copy that was not installed (a bare exe
; run from Downloads, say) updates itself through this installer:
;   /VERYSILENT /SUPPRESSMSGBOXES /NORESTART  no wizard
;   /RELAUNCH=1         start the installed Weft at the end
;   /OLDEXE=<path>      the bare exe, deleted once installed

#ifndef AppVersion
  #error Pass /DAppVersion=X.Y.Z
#endif
#ifndef SourceExe
  #error Pass /DSourceExe=<path to weft-windows.exe>
#endif

[Setup]
; Never change: Windows ties the installed app and its uninstaller to it.
AppId={{E728875C-77AD-40A9-921B-B0C23D57A3C1}
AppName=Weft
AppVersion={#AppVersion}
AppVerName=Weft {#AppVersion}
AppPublisher=Weft
AppPublisherURL=https://weft.frohub.eu/
AppSupportURL=https://github.com/fraustiz/weft/issues
AppUpdatesURL=https://github.com/fraustiz/weft/releases
VersionInfoVersion={#AppVersion}
; Per user: no UAC prompt, {autopf} is %LOCALAPPDATA%\Programs.
PrivilegesRequired=lowest
DefaultDirName={autopf}\Weft
DisableProgramGroupPage=yes
DisableDirPage=auto
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
WizardStyle=modern
Compression=lzma2
SolidCompression=yes
OutputBaseFilename=Weft-{#AppVersion}-windows-setup
UninstallDisplayName=Weft
UninstallDisplayIcon={app}\Weft.exe
#ifdef SetupIcon
SetupIconFile={#SetupIcon}
#endif
; A running Weft holds its exe: close it, then offer to start the new one.
CloseApplications=force
RestartApplications=no

[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Files]
Source: "{#SourceExe}"; DestDir: "{app}"; DestName: "Weft.exe"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\Weft"; Filename: "{app}\Weft.exe"
Name: "{autodesktop}\Weft"; Filename: "{app}\Weft.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\Weft.exe"; Description: "{cm:LaunchProgram,Weft}"; Flags: nowait postinstall skipifsilent
; A copy that was not installed moves here through a silent install
; (src/update.rs, migration_args): start the installed one.
Filename: "{app}\Weft.exe"; Flags: nowait; Check: RelaunchAsked

[UninstallRun]
; The tray keeps the app running with no window: stop it before removing it.
Filename: "{sys}\taskkill.exe"; Parameters: "/F /IM Weft.exe"; Flags: runhidden; RunOnceId: "StopWeft"

[UninstallDelete]
; What an interrupted self-update leaves next to the exe.
Type: files; Name: "{app}\Weft.exe.new"
Type: files; Name: "{app}\Weft.exe.old"

[Code]
const
  RunKey = 'Software\Microsoft\Windows\CurrentVersion\Run';
  RunValue = 'Weft';

{ "Start with Windows" (src/autostart.rs) is a Run value holding the path of
  the exe that turned it on. }
function StartsWithWindows(var Command: String): Boolean;
begin
  Result := RegQueryStringValue(HKCU, RunKey, RunValue, Command);
end;

function RelaunchAsked: Boolean;
begin
  Result := ExpandConstant('{param:RELAUNCH|0}') = '1';
end;

{ The bare exe a copy moved from: it has quit before this installer ran, but
  Windows may hold the file a moment longer. }
procedure DeleteOldExe;
var
  OldExe: String;
  Tries: Integer;
begin
  OldExe := ExpandConstant('{param:OLDEXE|}');
  if (OldExe = '') or (CompareText(ExtractFileExt(OldExe), '.exe') <> 0)
    or (CompareText(OldExe, ExpandConstant('{app}\Weft.exe')) = 0) then
    Exit;
  for Tries := 1 to 20 do
  begin
    if (not FileExists(OldExe)) or DeleteFile(OldExe) then
      Exit;
    Sleep(250);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  Command: String;
begin
  if CurStep <> ssPostInstall then
    Exit;
  { Someone who ran the bare exe before keeps "Start with Windows", now for
    the installed copy. The setting itself stays the app's. }
  if StartsWithWindows(Command) then
    RegWriteStringValue(HKCU, RunKey, RunValue,
      '"' + ExpandConstant('{app}\Weft.exe') + '" --startup');
  DeleteOldExe;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Command: String;
begin
  { Only an entry for this copy: another one may still be in use. }
  if (CurUninstallStep = usPostUninstall) and StartsWithWindows(Command)
    and (Pos(Lowercase(ExpandConstant('{app}\Weft.exe')), Lowercase(Command)) > 0) then
    RegDeleteValue(HKCU, RunKey, RunValue);
end;
