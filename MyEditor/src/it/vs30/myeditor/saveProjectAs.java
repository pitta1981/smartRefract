/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package it.vs30.myeditor;

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStreamWriter;
import javax.swing.JFileChooser;
import org.myorg.myapi.APIObject;
import org.myorg.myapi.FirstBrakeList;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionRegistration;
import org.openide.util.Exceptions;
import org.openide.util.NbBundle.Messages;

@ActionID(
        category = "File",
        id = "it.vs30.myeditor.saveProjectAs"
)
@ActionRegistration(
        displayName = "#CTL_saveProjectAs"
)
@ActionReference(path = "Menu/File", position = 1475, separatorBefore = 1462, separatorAfter = 1487)
@Messages("CTL_saveProjectAs=Save project")
public final class saveProjectAs implements ActionListener {

    @Override
    public void actionPerformed(ActionEvent e) {
        DocumentEditor de = DocumentEditor.findCurrent();
        if (de != null) {
            saveAs(de);
        }
    }

    /**
     * Chiede il file di destinazione e vi salva il progetto dell'editor.
     *
     * @return true solo se il progetto è stato effettivamente scritto
     */
    static boolean saveAs(DocumentEditor de) {
        JFileChooser fc = new JFileChooser();
        /*MyEditor editor = new MyEditor();
         editor.open();
         editor.requestActive();*/

        fc.setFileFilter(new OpenRefractFileFilter());
        fc.addChoosableFileFilter(new Seg2FileFilter());
        fc.setMultiSelectionEnabled(false);

        APIObject obj = de.obj;
        //APIObject obj = ((geometryViewerTopComponent) tc).active;
        //   ((MyViewerTopComponent) tc).jLabel2.setText("APIObject # trace " + obj.tr.length);
        if (obj.proj_file != null) {
            // Il formato standard è .orefract: lo si propone anche per i vecchi formati
            String name = obj.proj_file.getName().replaceFirst("(?i)\\.(txt|srefract|orefract)$", "");
            fc.setSelectedFile(new File(obj.proj_file.getAbsoluteFile().getParentFile(), name + ".orefract"));
        }

        if (obj.proj.licenza) {

            int returnVal = fc.showSaveDialog(null);
            //  int returnVal = fc.showSaveDialog(null);
            FileOutputStream fos = null;
            if (returnVal == JFileChooser.APPROVE_OPTION) {
                File file = fc.getSelectedFile();
                try {
                    // Check file extension to determine format
                    boolean useOpenRefractFormat = false;
                    if (file.getPath().toLowerCase().endsWith(".orefract")) {
                        useOpenRefractFormat = true;
                    } else if (!file.getPath().toLowerCase().endsWith(".txt") && 
                              !file.getPath().toLowerCase().endsWith(".orefract")) {
                        // Default to OpenRefract format if no extension specified
                        file = new File(file.getPath() + ".orefract");
                        useOpenRefractFormat = true;
                    }
                    
                    if (file.exists() && !file.equals(obj.proj_file)
                            && javax.swing.JOptionPane.showConfirmDialog(null,
                                    "Il file " + file.getName() + " esiste già. Sovrascriverlo?",
                                    "Conferma salvataggio", javax.swing.JOptionPane.YES_NO_OPTION)
                            != javax.swing.JOptionPane.YES_OPTION) {
                        return false;
                    }

                    if (useOpenRefractFormat) {
                        // Save in new OpenRefract JSON format
                        OpenRefractWriter.saveOpenRefractProject(file, obj);
                        System.out.println("Project saved as in OpenRefract format: " + file.getAbsolutePath());
                    } else {
                        // Save in legacy text format
                        saveLegacyFormat(file, obj);
                    }
                    de.markSaved(file);
                    return true;
                    
                } catch (Exception ex) {
                    // Senza notifica l'utente credeva di aver salvato un progetto perso.
                    System.out.println("Error saving project as: " + ex.getMessage());
                    ex.printStackTrace();
                    javax.swing.JOptionPane.showMessageDialog(null,
                            "Impossibile salvare il progetto:\n" + ex.getMessage(),
                            "Errore di salvataggio", javax.swing.JOptionPane.ERROR_MESSAGE);
                }

                //This is where a real application would open the file.
                //System.out.println("Opening: " + file.getName() + "." );
            } else {
                //log.append("Open command cancelled by user." + newline);
            }
        }
        return false;
    }

    public static void saveSmartRefractProject(File file, APIObject obj) throws IOException {
        // L'eccezione va propagata: inghiottirla lasciava all'utente un file
        // troncato o vuoto con la conferma di salvataggio avvenuto.
        try (FileOutputStream fos = new FileOutputStream(file);
             ObjectOutputStream oos = new ObjectOutputStream(fos)) {
            oos.writeObject(obj);
            oos.flush();
        }
    }
    
    /**
     * Saves project in legacy text format for backward compatibility
     */
    static void saveLegacyFormat(File file, APIObject obj) throws IOException {
        if (obj.TraceGroup == null || obj.TraceGroup.isEmpty()) {
            throw new IOException("Nessuno scoppio da salvare: il progetto è vuoto.");
        }
        if (!file.getPath().toLowerCase().endsWith(".txt")) {
            file = new File(file.getPath() + ".txt");
        }

        try (FileOutputStream fos = new FileOutputStream(file);
             OutputStreamWriter os = new OutputStreamWriter(fos)) {

            FirstBrakeList fl = obj.TraceGroup.get(0);
            os.write(fl.ch + "\n");
            os.write(fl.spaz_in + "\n");
            os.write(fl.spaz + "\n");

            for (int i = 0; i < obj.TraceGroup.size(); i++) {
                fl = obj.TraceGroup.get(i);

                String path = fl.fbp;
                String base = file.getParent();
                String relative = path; // Simplified relative path handling
                try {
                    relative = ResourceUtils.getRelativePath(path, base, File.separator);
                } catch (Exception e) {
                    // Use absolute path if relative path calculation fails
                }
                
                os.write(relative + "\n");
                os.write("" + fl.scoppio + "\n");
                for (int j = 0; j < fl.fb.length; j++) {
                    os.write(fl.fb[j].time + " ");
                }
                os.write("\n");
                os.write(fl.strato1 + "\n");
                os.write(fl.strato2 + "\n");
                os.write(fl.strato3 + "\n");
                os.write(fl.strato1R + "\n");
                os.write(fl.strato2R + "\n");
                os.write(fl.strato3R + "\n");
            }
            
            os.write("Elevation\n");
            for (int i = 0; i < fl.fb.length; i++) {
                os.write(fl.fb[i].z + " ");
            }

            os.flush();
        }

        // Also save binary format for compatibility
        File binaryFile = new File(file.getPath().replace(".txt", "") + ".srefract");
        saveSmartRefractProject(binaryFile, obj);
    }

    static class Seg2FileFilter extends javax.swing.filechooser.FileFilter {

        @Override
        public boolean accept(File f) {
            return f.isDirectory() || 
                   f.getName().toLowerCase().endsWith(".txt") ||
                   f.getName().toLowerCase().endsWith(".orefract");
        }

        @Override
        public String getDescription() {
            return "smartRefract project files (*.txt, *.orefract)";
        }
    }
    
    static class OpenRefractFileFilter extends javax.swing.filechooser.FileFilter {

        @Override
        public boolean accept(File f) {
            return f.isDirectory() || f.getName().toLowerCase().endsWith(".orefract");
        }

        @Override
        public String getDescription() {
            return "OpenRefract format (*.orefract)";
        }
    }

}
