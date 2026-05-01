package com.wxwagent;

import com.wxwagent.gui.MainFrame;
import lombok.extern.java.Log;

import javax.swing.*;
import java.util.logging.Level;

/**
 * 应用入口类，负责设置系统外观并启动主窗口。
 */
@Log
public class Main {

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                log.log(Level.WARNING, "设置系统外观失败", e);
            }
            new MainFrame().setVisible(true);
        });
    }
}
