package net.neoforged.neoforge.client.event;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.ICancellableEvent;

/**
 * NeoForge 屏幕输入事件的最小可加载实现。
 *
 * <p>MouseTweaks 这类模组在构造器里把监听方法注册进事件总线；JVM 解析方法
 * 签名时必须能找到这些嵌套类。ModWeft 不派发屏幕输入事件，但类形状和
 * 常用 getter 必须与 NeoForge 26.3 对齐，否则模组会在 register() 阶段
 * NoClassDefFoundError。
 */
public abstract class ScreenEvent extends Event {
    private final Screen screen;

    protected ScreenEvent(Screen screen) {
        this.screen = screen;
    }

    public Screen getScreen() {
        return screen;
    }

    public abstract static class MouseInput extends ScreenEvent {
        private final double mouseX;
        private final double mouseY;

        protected MouseInput(Screen screen, double mouseX, double mouseY) {
            super(screen);
            this.mouseX = mouseX;
            this.mouseY = mouseY;
        }

        public double getMouseX() {
            return mouseX;
        }

        public double getMouseY() {
            return mouseY;
        }
    }

    public abstract static class MouseButtonPressed extends MouseInput {
        private final MouseButtonEvent mouseEvent;
        private final boolean doubleClick;

        public MouseButtonPressed(Screen screen, MouseButtonEvent event, boolean doubleClick) {
            super(screen, event.x(), event.y());
            this.mouseEvent = event;
            this.doubleClick = doubleClick;
        }

        public MouseButtonEvent getMouseButtonEvent() {
            return mouseEvent;
        }

        public int getButton() {
            return mouseEvent.button();
        }

        public boolean isDoubleClick() {
            return doubleClick;
        }

        public static class Pre extends MouseButtonPressed implements ICancellableEvent {
            public Pre(Screen screen, MouseButtonEvent event, boolean doubleClick) {
                super(screen, event, doubleClick);
            }
        }

        public static class Post extends MouseButtonPressed {
            private final boolean handled;

            public Post(Screen screen, MouseButtonEvent event, boolean doubleClick, boolean handled) {
                super(screen, event, doubleClick);
                this.handled = handled;
            }

            public boolean wasClickHandled() {
                return handled;
            }
        }
    }

    public abstract static class MouseButtonReleased extends MouseInput {
        private final MouseButtonEvent mouseEvent;

        public MouseButtonReleased(Screen screen, MouseButtonEvent event) {
            super(screen, event.x(), event.y());
            this.mouseEvent = event;
        }

        public MouseButtonEvent getMouseButtonEvent() {
            return mouseEvent;
        }

        public int getButton() {
            return mouseEvent.button();
        }

        public static class Pre extends MouseButtonReleased implements ICancellableEvent {
            public Pre(Screen screen, MouseButtonEvent event) {
                super(screen, event);
            }
        }

        public static class Post extends MouseButtonReleased {
            private final boolean handled;

            public Post(Screen screen, MouseButtonEvent event, boolean handled) {
                super(screen, event);
                this.handled = handled;
            }

            public boolean wasReleaseHandled() {
                return handled;
            }
        }
    }

    public abstract static class MouseScrolled extends MouseInput {
        private final double scrollDeltaX;
        private final double scrollDeltaY;

        public MouseScrolled(Screen screen, double mouseX, double mouseY,
                             double scrollDeltaX, double scrollDeltaY) {
            super(screen, mouseX, mouseY);
            this.scrollDeltaX = scrollDeltaX;
            this.scrollDeltaY = scrollDeltaY;
        }

        public double getScrollDeltaX() {
            return scrollDeltaX;
        }

        public double getScrollDeltaY() {
            return scrollDeltaY;
        }

        public static class Pre extends MouseScrolled implements ICancellableEvent {
            public Pre(Screen screen, double mouseX, double mouseY,
                       double scrollDeltaX, double scrollDeltaY) {
                super(screen, mouseX, mouseY, scrollDeltaX, scrollDeltaY);
            }
        }

        public static class Post extends MouseScrolled {
            public Post(Screen screen, double mouseX, double mouseY,
                        double scrollDeltaX, double scrollDeltaY) {
                super(screen, mouseX, mouseY, scrollDeltaX, scrollDeltaY);
            }
        }
    }

    public abstract static class MouseDragged extends MouseInput {
        private final MouseButtonEvent mouseEvent;
        private final double dragX;
        private final double dragY;

        public MouseDragged(Screen screen, MouseButtonEvent event, double dragX, double dragY) {
            super(screen, event.x(), event.y());
            this.mouseEvent = event;
            this.dragX = dragX;
            this.dragY = dragY;
        }

        public MouseButtonEvent getMouseButtonEvent() {
            return mouseEvent;
        }

        public int getMouseButton() {
            return mouseEvent.button();
        }

        public double getDragX() {
            return dragX;
        }

        public double getDragY() {
            return dragY;
        }

        public static class Pre extends MouseDragged implements ICancellableEvent {
            public Pre(Screen screen, MouseButtonEvent event, double dragX, double dragY) {
                super(screen, event, dragX, dragY);
            }
        }

        public static class Post extends MouseDragged {
            public Post(Screen screen, MouseButtonEvent event, double dragX, double dragY) {
                super(screen, event, dragX, dragY);
            }
        }
    }
}
