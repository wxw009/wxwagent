package top.wxw.wxwagent;

import com.formdev.flatlaf.FlatLightLaf;
import top.wxw.wxwagent.gui.MainFrame;
import lombok.extern.slf4j.Slf4j;

import javax.swing.*;
import java.awt.*;

/**
 * 应用入口类，负责设置系统外观并启动主窗口。
 */
@Slf4j
public class Main {

    private static JWindow splash;

    public static void main(String[] args) {
        FlatLightLaf.setup();

        SwingUtilities.invokeLater(() -> {
            splash = createSplash();
            splash.setVisible(true);
            // 延后创建主窗口，让启动页先绘制
            SwingUtilities.invokeLater(() -> {
                MainFrame frame = new MainFrame();
                // 在后台线程中初始化 MCP，避免阻塞启动页和 UI
                new Thread(() -> {
                    frame.initializeMcp();
                    SwingUtilities.invokeLater(() -> {
                        splash.dispose();
                        frame.setVisible(true);
                    });
                }, "mcp-init").start();
            });
        });
    }

    private static JWindow createSplash() {
        JWindow window = new JWindow();
        window.setSize(360, 180);
        window.setLocationRelativeTo(null);

        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(UIManager.getColor("Panel.background"));
        panel.setBorder(BorderFactory.createLineBorder(Color.GRAY));

        JLabel iconLabel = new JLabel("wxwagent", SwingConstants.CENTER);
        iconLabel.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 28));

        JLabel statusLabel = new JLabel("正在启动...", SwingConstants.CENTER);
        statusLabel.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        statusLabel.setForeground(Color.GRAY);

        panel.add(iconLabel, BorderLayout.CENTER);
        panel.add(statusLabel, BorderLayout.SOUTH);

        window.add(panel);
        return window;
    }
}
