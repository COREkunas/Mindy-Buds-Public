package lt.mindylab.buds;

import javax.swing.*;
import javax.swing.border.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import org.json.*;

/** Windows recording library and explicit MindyLink/Forge sender. */
public final class DesktopMain {
    private static final Color BG = new Color(15, 20, 29), CARD = new Color(24, 31, 43), TEXT = new Color(232, 237, 246), MUTED = new Color(158, 172, 194), ACCENT = new Color(115, 213, 197);
    private final JFrame frame = new JFrame("Mindy Buds");
    private final File data, support; private final RecordingLibrary library; private final DesktopVault vault;
    private final ExecutorService work = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "Buds-work"); t.setDaemon(true); return t; });
    private Future<?> task; private volatile MindyLinkClient activeClient; private volatile MindyLinkClient.LoginAttempt loginAttempt;
    private MindyLinkClient.Account account; private long generation;
    private final DefaultListModel<RecordingLibrary.Recording> rows = new DefaultListModel<>();
    private final JList<RecordingLibrary.Recording> recordings = new JList<>(rows);
    private final JLabel status = label("Paruošta. Importuokite įrašą arba patikrinkite ausines.", MUTED, 13);
    private final JLabel accountState = label("Neprisijungta prie MindyLink", MUTED, 13);
    private final JTextArea details = area(), device = area(), transcript = area();
    private final JProgressBar progress = new JProgressBar(0, 100);
    private final JTextField server = new JTextField(), email = new JTextField(), address = new JTextField("02:00:00:00:00:01");
    private final JPasswordField password = new JPasswordField();
    private final JComboBox<Host> hosts = new JComboBox<>(); private final JComboBox<String> kind = new JComboBox<>(new String[]{"Skambutis", "Susitikimas"});
    private final List<JButton> idleButtons = new ArrayList<>(); private final DesktopPlayer player = new DesktopPlayer();
    private final JButton stop = button("Sustabdyti veiksmą", this::cancel, false);
    private static final class Host {
        final String id, name; Host(JSONObject j) throws Exception { id = j.getString("id"); name = j.getString("name"); }
        @Override public String toString() { return name; }
    }
    private interface Operation { void run(long epoch) throws Exception; }
    private DesktopMain(File data, File support) throws Exception {
        this.data = data; this.support = support; library = new RecordingLibrary(new File(data, "recordings")); vault = new DesktopVault(data, new File(support, "dpapi.ps1"));
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE); frame.setMinimumSize(new Dimension(900, 650)); frame.setSize(1160, 780);
        frame.addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent e) { cancel(); player.stop(); if (account != null) account.destroy(); work.shutdownNow(); frame.dispose(); } });
        JPanel root = panel(new BorderLayout(0, 18)); root.setBorder(new EmptyBorder(24, 28, 20, 28));
        JPanel heading = panel(new BorderLayout()); JPanel brand = panel(new GridLayout(2, 1, 0, 4)); brand.add(label("Mindy Buds", TEXT, 30)); brand.add(label("Jūsų įrašai · Galaxy Buds4 Pro → Forge", MUTED, 14)); heading.add(brand, BorderLayout.WEST);
        JLabel badge = label("TYRIMŲ VERSIJA  0.1.0", ACCENT, 12); heading.add(badge, BorderLayout.EAST); root.add(heading, BorderLayout.NORTH);
        JTabbedPane tabs = new JTabbedPane(); tabs.addTab("Įrašai", recordingPanel()); tabs.addTab("Ausinės", devicePanel()); tabs.addTab("Forge paskyra", accountPanel()); root.add(tabs);
        JPanel footer = panel(new BorderLayout(12, 6)); progress.setPreferredSize(new Dimension(180, 8)); progress.setForeground(ACCENT); footer.add(status); footer.add(progress, BorderLayout.SOUTH); footer.add(stop, BorderLayout.EAST); stop.setEnabled(false); root.add(footer, BorderLayout.SOUTH);
        frame.setContentPane(root); frame.setLocationRelativeTo(null); frame.setVisible(true);
        begin("Atveriama vietinė biblioteka…", epoch -> {
            List<RecordingLibrary.Recording> found = library.list(); MindyLinkClient.Account saved = null; String issue = null;
            try { saved = vault.load(); } catch (Exception e) { issue = "Biblioteka atverta. Išsaugotos paskyros atverti nepavyko — prisijunkite iš naujo."; }
            MindyLinkClient.Account loaded = saved; String note = issue;
            ui(epoch, () -> { replaceRows(found); account = loaded; updateAccount(); if (note != null) status.setText(note); });
        });
    }
    private JPanel recordingPanel() {
        JPanel root = padded(new BorderLayout(18, 16));
        JPanel top = panel(new FlowLayout(FlowLayout.LEFT, 8, 0)); top.add(button("Importuoti WAV", this::importWav, true)); top.add(button("Atverti biblioteką", () -> { try { Desktop.getDesktop().open(library.root); } catch (Exception e) { message("Nepavyko atverti aplanko."); } }, true)); root.add(top, BorderLayout.NORTH);
        recordings.setSelectionMode(ListSelectionModel.SINGLE_SELECTION); recordings.setBackground(CARD); recordings.setForeground(TEXT); recordings.setFixedCellHeight(74);
        recordings.setCellRenderer((list, row, index, selected, focus) -> {
            JPanel p = new JPanel(new GridLayout(2, 1, 0, 6)); p.setBorder(new EmptyBorder(12, 14, 10, 12)); p.setBackground(selected ? new Color(41, 67, 75) : CARD);
            p.add(label(row.label, TEXT, 15)); p.add(label(new SimpleDateFormat("MM-dd HH:mm").format(new Date(row.createdAt)) + "  ·  " + duration(row.seconds()) + (row.partial ? "  ·  Su garso tarpais" : ""), MUTED, 12)); return p;
        });
        recordings.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) showSelection(); });
        JScrollPane list = new JScrollPane(recordings); list.setPreferredSize(new Dimension(330, 300)); list.setBorder(new LineBorder(CARD));
        JPanel right = panel(new BorderLayout(0, 14)); details.setText("Pasirinkite įrašą.\n\nOriginalas išsaugomas. Forge siunčiama atskira 16 kHz mono kopija."); details.setRows(5); right.add(details, BorderLayout.NORTH);
        transcript.setText("Čia atsiras patikrintas Forge transkriptas."); JScrollPane text = new JScrollPane(transcript); text.setBorder(new LineBorder(CARD)); right.add(text);
        JPanel actions = panel(new GridLayout(0, 1, 0, 10)); JPanel playback = panel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        playback.add(button("Klausyti", this::play, true)); playback.add(button("Stabdyti garsą", player::stop, false)); playback.add(button("Eksportuoti WAV", this::exportWav, true)); actions.add(playback);
        JPanel target = panel(new BorderLayout(8, 0)); target.add(hosts); target.add(button("Atnaujinti PC", this::loadHosts, true), BorderLayout.EAST); actions.add(target);
        JPanel send = panel(new FlowLayout(FlowLayout.LEFT, 8, 0)); send.add(kind); send.add(button("Siųsti / tęsti Forge", this::send, true)); actions.add(send);
        actions.add(label("Siunčiamas tik pasirinktas įrašas. Forge išsaugo garsą ir paruošia tekstą.", MUTED, 12)); right.add(actions, BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, list, right); split.setResizeWeight(0.34); split.setBorder(null); root.add(split); return root;
    }
    private JPanel devicePanel() {
        JPanel root = padded(new BorderLayout(0, 16)); JPanel top = panel(new GridLayout(0, 1, 0, 12));
        top.add(label("Galaxy Buds4 Pro", TEXT, 24)); top.add(label("Būsenos patikra per komandų eilutės transportą", MUTED, 14));
        JPanel line = panel(new BorderLayout(10, 0)); address.setColumns(20); line.add(address); line.add(button("Skaityti ausinių būseną", this::probe, true), BorderLayout.EAST); top.add(line); root.add(top, BorderLayout.NORTH);
        device.setText("D003 pakeisto pavadinimo duomenys anksčiau išliko po dėklo ciklo.\n\nPakeistos instrukcijos vykdymas ir skambučio garso eksportas dar nepatvirtinti.\nŠi programa nesiunčia firmware ir nenaudoja kompiuterio mikrofono kaip ausinių skambučio šaltinio.\n\nPatikrai ausinės turi būti prijungtos prie šio PC. Vienu metu naudokite vieną diagnostikos klientą."); root.add(new JScrollPane(device));
        root.add(label("Garso gavimo valdikliai bus aktyvuoti tik patikrinus ausinių eksporto protokolą.", ACCENT, 13), BorderLayout.SOUTH); return root;
    }
    private JPanel accountPanel() {
        JPanel root = padded(new BorderLayout()); JPanel form = panel(new GridBagLayout()); GridBagConstraints c = new GridBagConstraints(); c.insets = new Insets(8, 0, 8, 12); c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        String[] labels = {"MindyLink serveris (https://…)", "El. paštas", "Slaptažodis"}; JComponent[] fields = {server, email, password};
        for (int i = 0; i < labels.length; i++) { c.gridx = 0; c.gridy = i * 2; form.add(label(labels[i], MUTED, 13), c); c.gridy++; fields[i].setPreferredSize(new Dimension(500, 38)); form.add(fields[i], c); }
        JPanel buttons = panel(new FlowLayout(FlowLayout.LEFT, 8, 0)); buttons.add(button("Prisijungti", this::login, true)); buttons.add(button("Atsijungti", this::logout, true)); c.gridy = 6; form.add(buttons, c); c.gridy = 7; form.add(accountState, c);
        JTextArea note = area(); note.setText("Naudokite tą pačią MindyLink paskyrą kaip Forge.\nPrisijungus patvirtinkite naują įrenginį savo Forge ir atnaujinkite PC sąrašą.\n\nSlaptažodis nesaugomas. Prisijungimo raktai saugomi naudojant šio Windows vartotojo apsaugą.\nPasirinktam PC garsas siunčiamas šifruotu MindyLink ryšiu."); c.gridy = 8; form.add(note, c); root.add(form, BorderLayout.NORTH); return root;
    }
    private void login() {
        String url = server.getText(), mail = email.getText(); char[] secret = password.getPassword(); password.setText("");
        begin("Jungiamasi prie MindyLink…", epoch -> {
            MindyLinkClient.Account logged;
            try (MindyLinkClient.LoginAttempt attempt = new MindyLinkClient.LoginAttempt()) { loginAttempt = attempt; logged = attempt.login(url, mail, secret, identity(), false); }
            finally { loginAttempt = null; Arrays.fill(secret, '\0'); }
            try { Checks.cancelled(); vault.save(logged); }
            catch (Exception e) { logged.destroy(); throw e; }
            ui(epoch, () -> { if (account != null) account.destroy(); account = logged; hosts.removeAllItems(); updateAccount(); status.setText("Prisijungta. Patvirtinkite įrenginį Forge ir atnaujinkite PC sąrašą."); });
        });
    }
    private String identity() throws Exception {
        File file = new File(data, "device-id.txt"); if (file.isFile()) return Checks.id(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.US_ASCII).trim());
        String id = UUID.randomUUID().toString(); Checks.atomicBytes(file, id.getBytes(StandardCharsets.US_ASCII)); return id;
    }
    private void logout() { begin("Atsijungiama…", epoch -> { vault.clear(); ui(epoch, () -> { if (account != null) account.destroy(); account = null; hosts.removeAllItems(); updateAccount(); }); }); }
    private void updateAccount() { accountState.setText(account == null ? "Neprisijungta prie MindyLink" : "Prisijungta: " + account.email); if (account != null) { server.setText(account.server); email.setText(account.email); } }
    private void loadHosts() {
        if (account == null) { message("Pirmiausia prisijunkite skiltyje „Forge paskyra“."); return; } MindyLinkClient.Account selected = account;
        begin("Ieškoma patvirtintų Forge kompiuterių…", epoch -> {
            JSONArray devices; try (MindyLinkClient client = new MindyLinkClient(selected)) { activeClient = client; devices = client.devices(); } finally { activeClient = null; }
            List<Host> found = new ArrayList<>(); for (int i = 0; i < devices.length(); i++) { JSONObject d = devices.getJSONObject(i); if (d.optString("role").equals("forge") && d.optBoolean("approved") && d.optBoolean("online")) found.add(new Host(d)); }
            ui(epoch, () -> { hosts.removeAllItems(); for (Host host : found) hosts.addItem(host); status.setText(found.isEmpty() ? "Nėra pasiekiamo patvirtinto Forge. Atverkite Forge ir patvirtinkite įrenginį." : "Pasirinkite Forge kompiuterį įrašui siųsti."); });
        });
    }
    private void importWav() {
        JFileChooser chooser = new JFileChooser(); chooser.setDialogTitle("Pasirinkite PCM16 WAV įrašą"); chooser.setFileFilter(new FileNameExtensionFilter("PCM16 WAV · 8/16/32/48 kHz", "wav"));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return; File source = chooser.getSelectedFile(); String name = source.getName().replaceFirst("(?i)\\.wav$", ""); if (name.length() > 120) name = name.substring(0, 120); final String title = name;
        begin("Importuojamas įrašas ir ruošiama Forge kopija…", epoch -> {
            RecordingLibrary.Recording imported; try (InputStream in = new FileInputStream(source)) { imported = library.importWav(in, title); }
            List<RecordingLibrary.Recording> found = library.list(); ui(epoch, () -> { replaceRows(found); for (int i = 0; i < rows.size(); i++) if (rows.get(i).id.equals(imported.id)) recordings.setSelectedIndex(i); status.setText("Įrašas išsaugotas. Originalas nepakeistas."); });
        });
    }
    private void replaceRows(List<RecordingLibrary.Recording> found) { rows.clear(); for (RecordingLibrary.Recording row : found) rows.addElement(row); if (!rows.isEmpty()) recordings.setSelectedIndex(0); }
    private void showSelection() {
        RecordingLibrary.Recording r = recordings.getSelectedValue(); player.stop(); transcript.setText("Čia atsiras pasirinkto įrašo patikrintas Forge transkriptas.");
        if (r == null) return; details.setText(r.label + "\n" + duration(r.seconds()) + " · " + r.sourceRate + " Hz · " + (r.sourceChannels == 2 ? "stereo" : "mono")
            + "\nKilmė: " + r.originDescription() + "\nForge kopija: 16 kHz mono · " + String.format(Locale.ROOT, "%.2f MB", r.pcmBytes / 1000000.0));
    }
    private void play() { RecordingLibrary.Recording r = recordings.getSelectedValue(); if (r == null) { message("Pasirinkite įrašą."); return; } player.play(r.playback, () -> {}, this::message); }
    private void exportWav() {
        RecordingLibrary.Recording r = recordings.getSelectedValue(); if (r == null) { message("Pasirinkite įrašą."); return; }
        JFileChooser chooser = new JFileChooser(); chooser.setSelectedFile(new File("MindyBuds-" + r.id.substring(0, 8) + ".wav")); if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return; File destination = chooser.getSelectedFile();
        if (destination.exists() && JOptionPane.showConfirmDialog(frame, "Pakeisti pasirinktą failą?", "WAV eksportas", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        begin("Eksportuojamas originalus WAV…", epoch -> { r.verify(); Checks.require(!destination.getCanonicalPath().startsWith(library.root.getCanonicalPath() + File.separator), "Eksportui pasirinkite aplanką už bibliotekos ribų."); java.nio.file.Files.copy(r.original.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); ui(epoch, () -> status.setText("Originalus WAV eksportuotas.")); });
    }
    private void send() {
        RecordingLibrary.Recording r = recordings.getSelectedValue(); Host host = (Host) hosts.getSelectedItem(); MindyLinkClient.Account selected = account;
        if (r == null || host == null || selected == null) { message("Pasirinkite įrašą ir patvirtintą Forge kompiuterį."); return; } String type = kind.getSelectedIndex() == 0 ? "call" : "meeting";
        begin("Ruošiamas pasirinktas įrašas…", epoch -> {
            ForgeUpload.Result result; try (MindyLinkClient client = new MindyLinkClient(selected)) { activeClient = client; result = new ForgeUpload(client, (s,p) -> ui(epoch, () -> { status.setText(s); progress.setValue(p); })).send(r, selected.scope(host.id), host.id, type); } finally { activeClient = null; }
            String text = result.transcript == null ? null : Checks.utf8(java.nio.file.Files.readAllBytes(result.transcript.toPath()));
            ui(epoch, () -> { if (text != null) { transcript.setText(text); transcript.setCaretPosition(0); status.setText("Patikrintas transkriptas gautas. Garsas išsaugotas Forge."); } else status.setText(result.phase.equals("processing") ? "Forge dar ruošia tekstą. Vėliau spauskite „Siųsti / tęsti Forge“." : "Forge darbas nebaigtas (" + result.phase + "). Įrašas išsaugotas."); });
        });
    }
    private void probe() {
        String mac = address.getText().trim(); if (!mac.matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")) { message("Įveskite Bluetooth adresą AA:BB:CC:DD:EE:FF."); return; }
        begin("Skaitoma ausinių būsena…", epoch -> {
            File log = new File(data, "diagnostics"); Checks.require(log.isDirectory() || log.mkdir(), "Nepavyko sukurti diagnostikos aplanko."); File output = new File(log, UUID.randomUUID() + ".json");
            String shell = "C:\\Program Files\\PowerShell\\7\\pwsh.exe"; Checks.require(new File(shell).isFile(), "Šiai būsenos patikrai reikia PowerShell 7.");
            Process p = new ProcessBuilder(shell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", new File(support, "Get-BudsDashboardName.ps1").getAbsolutePath(), "-Address", mac, "-OutputPath", output.getAbsolutePath()).redirectErrorStream(true).redirectOutput(new File(log, "last-process.txt")).start();
            try { Checks.require(p.waitFor(25, TimeUnit.SECONDS), "Ausinių patikra užtruko per ilgai."); Checks.require(p.exitValue() == 0 && output.isFile(), "Ausinių valdymo ryšys neatsakė. Windows garso ryšys gali likti aktyvus."); }
            finally { p.destroyForcibly(); }
            JSONObject result = Checks.json(output, 65536); Map<Integer, byte[]> values = new LinkedHashMap<>(); JSONArray props = result.getJSONArray("properties");
            for (int i = 0; i < props.length(); i++) { JSONObject prop = props.getJSONObject(i); String hex = prop.getString("hex"); Checks.require(hex.length() % 2 == 0 && hex.matches("[0-9A-Fa-f]*"), "Netinkamas diagnostikos atsakymas."); byte[] bytes = new byte[hex.length()/2]; for (int j = 0; j < bytes.length; j++) bytes[j] = (byte) Integer.parseInt(hex.substring(j*2,j*2+2),16); values.put(prop.getInt("id"),bytes); }
            String text = new BudsWire.Status(values).describe(); ui(epoch, () -> device.setText(text));
        });
    }
    private void begin(String message, Operation operation) {
        if (task != null && !task.isDone()) return; final long epoch = ++generation; setBusy(true); status.setText(message); progress.setValue(0);
        task = work.submit(() -> { try { operation.run(epoch); } catch (Exception failure) { ui(epoch, () -> status.setText(safe(failure))); } finally { ui(epoch, () -> setBusy(false)); } });
    }
    private void cancel() {
        if (task == null || task.isDone()) return; ++generation;
        if (loginAttempt != null) loginAttempt.close(); if (activeClient != null) activeClient.close(); task.cancel(true); player.stop();
        status.setText("Veiksmas sustabdytas. Originalai ir siuntimo būsena išsaugoti."); setBusy(false);
    }
    private void ui(long epoch, Runnable action) { SwingUtilities.invokeLater(() -> { if (generation == epoch && frame.isDisplayable()) action.run(); }); }
    private void setBusy(boolean busy) { for (JButton b : idleButtons) b.setEnabled(!busy); stop.setEnabled(busy); recordings.setEnabled(!busy); hosts.setEnabled(!busy); kind.setEnabled(!busy); }
    private JButton button(String text, Runnable action, boolean idle) { JButton b = new JButton(text); b.setFocusPainted(false); b.addActionListener(e -> action.run()); if (idle) idleButtons.add(b); return b; }
    private void message(String text) { SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(frame, text, "Mindy Buds", JOptionPane.INFORMATION_MESSAGE)); }
    private static String safe(Exception e) { String m = e.getMessage(); return m == null || m.length() > 300 ? "Veiksmas nebaigtas. Įrašai išsaugoti." : m.replace('\n', ' '); }
    private static String duration(double seconds) { int n = (int) seconds; return String.format(Locale.ROOT, "%d:%02d", n/60, n%60); }
    private static JPanel panel(LayoutManager layout) { JPanel p = new JPanel(layout); p.setBackground(BG); return p; }
    private static JPanel padded(LayoutManager layout) { JPanel p = panel(layout); p.setBorder(new EmptyBorder(20, 16, 16, 16)); return p; }
    private static JLabel label(String text, Color color, int size) { JLabel l = new JLabel(text); l.setForeground(color); l.setFont(new Font("Segoe UI", Font.PLAIN, size)); return l; }
    private static JTextArea area() { JTextArea a = new JTextArea(); a.setEditable(false); a.setLineWrap(true); a.setWrapStyleWord(true); a.setFont(new Font("Segoe UI", Font.PLAIN, 14)); a.setBackground(CARD); a.setForeground(TEXT); a.setBorder(new EmptyBorder(14, 14, 14, 14)); return a; }
    public static void main(String[] args) {
        if(args.length>0&&args[0].equals("--convert-bca")){
            try{CallAudioCli.main(Arrays.copyOfRange(args,1,args.length));}catch(Exception e){System.err.println(safe(e));System.exit(1);}return;
        }
        File data = new File(System.getenv("LOCALAPPDATA"), "MindyBuds"), support = new File(System.getProperty("buds.support", "support"));
        for (int i = 0; i + 1 < args.length; i++) { if (args[i].equals("--data")) data = new File(args[++i]); else if (args[i].equals("--support")) support = new File(args[++i]); }
        final File folder = data, helpers = support;
        SwingUtilities.invokeLater(() -> { try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); new DesktopMain(folder, helpers); } catch (Exception e) { JOptionPane.showMessageDialog(null, "Nepavyko paleisti Mindy Buds: " + safe(e)); } });
    }
}
