; Makes the installer. The build scripts call this with -DVERSION=2.7, and the paths -DEXE, -DICON and -DOUT.
Unicode true
!include MUI2.nsh
!include x64.nsh
!include WinVer.nsh

!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\Relay"
!define VERB "Software\Classes\*\shell\SendWithRelay"

Name "Relay"
OutFile "${OUT}"
InstallDir "$PROGRAMFILES64\Relay"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
ManifestDPIAware true
BrandingText " "
VIProductVersion "${VERSION}.0.0"
VIAddVersionKey "ProductName" "Relay"
VIAddVersionKey "FileDescription" "Relay Setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" ""

!define MUI_ICON "${ICON}"
!define MUI_UNICON "${ICON}"
!define MUI_WELCOMEPAGE_TITLE "Install Relay"
!define MUI_WELCOMEPAGE_TEXT "Copy on your PC and paste on your Android phone, or the other way around.$\r$\n$\r$\nThis also lets phones on your network reach Relay through Windows Firewall, and adds Send with Relay to the menu of files."
!define MUI_FINISHPAGE_TITLE "Relay is installed"
!define MUI_FINISHPAGE_TEXT "You will find its icon at the right end of the taskbar, behind the ^ arrow if you don't see it."
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "Open Relay"
!define MUI_FINISHPAGE_RUN_FUNCTION Open
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

; Through Explorer, so that Relay doesn't run as an administrator: Windows wouldn't let files be dropped on it then.
Function Open
  Exec '"$WINDIR\explorer.exe" "$INSTDIR\Relay.exe"'
FunctionEnd

; Relay ends by itself when asked. Waits up to 10 seconds until its file is free.
!macro Close UN
Function ${UN}CloseRelay
  FindWindow $0 "RelayMain"
  ${If} $0 <> 0
    SendMessage $0 16 0 0 /TIMEOUT=5000
  ${EndIf}
  StrCpy $1 0
  ${While} $1 < 40
    ${IfNot} ${FileExists} "$INSTDIR\Relay.exe"
      Return
    ${EndIf}
    ClearErrors
    FileOpen $2 "$INSTDIR\Relay.exe" a
    ${IfNot} ${Errors}
      FileClose $2
      Return
    ${EndIf}
    Sleep 250
    IntOp $1 $1 + 1
  ${EndWhile}
  ; One without a window waits for something that security software holds back. It keeps its file, under another name, until it ends.
  FindWindow $0 "RelayMain"
  ${If} $0 = 0
    Delete "$INSTDIR\Relay.old"
    ClearErrors
    Rename "$INSTDIR\Relay.exe" "$INSTDIR\Relay.old"
    ${IfNot} ${Errors}
      Delete /REBOOTOK "$INSTDIR\Relay.old"
      SetRebootFlag false
      Return
    ${EndIf}
  ${EndIf}
  MessageBox MB_OK|MB_ICONEXCLAMATION "Relay is still open. Quit it from its icon in the taskbar, then try again." /SD IDOK
  Abort
FunctionEnd
!macroend
!insertmacro Close ""
!insertmacro Close "un."

Function .onInit
  ${IfNot} ${RunningX64}
  ${OrIfNot} ${AtLeastWin10}
    MessageBox MB_OK|MB_ICONSTOP "Relay needs Windows 10 or 11, 64-bit." /SD IDOK
    Abort
  ${EndIf}
  SetRegView 64
FunctionEnd

Function un.onInit
  SetRegView 64
FunctionEnd

Section
  SetShellVarContext all
  Call CloseRelay
  SetOutPath "$INSTDIR"
  File "${EXE}"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\Relay.lnk" "$INSTDIR\Relay.exe"

  WriteRegStr HKLM "${VERB}" "" "Send with Relay"
  WriteRegStr HKLM "${VERB}" "Icon" "$INSTDIR\Relay.exe"
  WriteRegStr HKLM "${VERB}" "MultiSelectModel" "Player"
  WriteRegStr HKLM "${VERB}\command" "" '"$INSTDIR\Relay.exe" --send "%1"'

  ; Keeps a rule that is there already. Security software may hold a new one back; Windows then asks when Relay starts.
  nsExec::Exec /TIMEOUT=15000 '"$INSTDIR\Relay.exe" --allow-firewall'
  Pop $0

  WriteRegStr HKLM "${KEY}" "DisplayName" "Relay"
  WriteRegStr HKLM "${KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "${KEY}" "DisplayIcon" "$INSTDIR\Relay.exe"
  WriteRegStr HKLM "${KEY}" "Publisher" "Relay"
  WriteRegStr HKLM "${KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "${KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "${KEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKLM "${KEY}" "NoModify" 1
  WriteRegDWORD HKLM "${KEY}" "NoRepair" 1
  SectionGetSize 0 $0
  WriteRegDWORD HKLM "${KEY}" "EstimatedSize" $0
SectionEnd

Section Uninstall
  SetShellVarContext all
  Call un.CloseRelay
  nsExec::Exec /TIMEOUT=15000 '"$SYSDIR\netsh.exe" advfirewall firewall delete rule name=all dir=in program="$INSTDIR\Relay.exe"'
  Pop $0
  DeleteRegKey HKLM "${VERB}"
  DeleteRegKey HKLM "${KEY}"
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "Relay"
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run" "Relay"
  Delete "$SMPROGRAMS\Relay.lnk"
  Delete "$INSTDIR\Relay.exe"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  ; The key for the phone, the settings and what the windows keep. Only what Relay makes itself.
  SetShellVarContext current
  Delete "$LOCALAPPDATA\Relay\settings.json"
  Delete "$LOCALAPPDATA\Relay\relay.log"
  Delete "$LOCALAPPDATA\Relay\relay.log.old"
  RMDir /r "$LOCALAPPDATA\Relay\WebView2"
  RMDir "$LOCALAPPDATA\Relay"
SectionEnd
