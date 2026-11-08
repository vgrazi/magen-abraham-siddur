#import <Foundation/Foundation.h>

// iOS does not let apps change Focus / Do Not Disturb, so this reports itself as unsupported.
@interface org_siddur_smart_DoNotDisturbNativeImpl : NSObject {
}

-(BOOL)hasAccess;
-(void)openAccessSettings;
-(int)getFilter;
-(void)setFilter:(int)param;
-(BOOL)isSupported;
@end
